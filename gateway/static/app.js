// The sale page: join, wait with jitter, reserve, pay. Every call goes through the gateway on the same origin.
'use strict';

const $ = (id) => document.getElementById(id);
let queueToken = null;
let accessToken = null;
let reserveKey = null; // one Idempotency-Key per reserve attempt, reused on retry

function say(text) {
  $('message').textContent = text;
}

async function call(method, path, headers = {}) {
  const response = await fetch(path, { method, headers });
  let body = {};
  try { body = await response.json(); } catch (e) { /* empty body */ }
  return { status: response.status, body };
}

async function showSale() {
  const { status, body } = await call('GET', '/sale');
  if (status !== 200) { $('sale').textContent = 'The sale is unavailable right now.'; return; }
  $('item').textContent = body.item;
  $('sale').textContent = `${body.price} ${body.currency} · ${body.status.replace('_', ' ')} · about ${body.stock} left`;
}

async function join() {
  const userId = $('user').value.trim();
  const { status, body } = await call('POST', '/queue/join', { 'X-User-Id': userId });
  if (status !== 200) { say(body.error === 'invalid_user_id' ? 'That user id is not valid.' : 'Could not join.'); return; }
  queueToken = body.token;
  $('join').hidden = true;
  $('queue').hidden = false;
  poll();
}

async function poll() {
  const { status, body } = await call('GET', '/queue/status', { Authorization: `Bearer ${queueToken}` });
  if (status === 200 && body.state === 'admitted') {
    accessToken = body.accessToken;
    $('queue').hidden = true;
    $('buy').hidden = false;
    return;
  }
  if (status === 200) {
    $('queue-status').textContent = `${body.ahead} ahead of you, about ${body.etaSeconds} s.`;
  }
  // Jitter: 1 to 3 s, so a crowd doesn't poll in step.
  setTimeout(poll, 1000 + Math.random() * 2000);
}

async function reserve() {
  reserveKey = reserveKey || crypto.randomUUID();
  const { status, body } = await call('POST', '/sale/reserve',
    { Authorization: `Bearer ${accessToken}`, 'Idempotency-Key': reserveKey });
  if (status === 201 || (status === 409 && body.error === 'already_reserved' && body.reservationId)) {
    say(`Held until ${new Date(body.expiresAt).toLocaleTimeString()}.`);
    $('reserve-button').hidden = true;
    $('pay-button').hidden = false;
    return;
  }
  const reasons = { sold_out: 'Sold out.', not_started: 'The sale has not started yet.',
    already_reserved: 'You already bought one.', rate_limited: 'Too many tries; wait a moment.' };
  say(reasons[body.error] || 'Could not reserve; try again.');
}

async function pay() {
  const { status, body } = await call('POST', '/sale/pay', { Authorization: `Bearer ${accessToken}` });
  if (status === 202) { say('Payment pending…'); setTimeout(pay, 1000); return; }
  if (status === 200) { say(`Paid. Order ${body.orderId}.`); $('pay-button').hidden = true; return; }
  const reasons = { expired: 'Your hold expired.', payment_failed: 'The payment was declined.',
    payment_unavailable: 'Payment is unavailable; try again.', rate_limited: 'Too many tries; wait a moment.' };
  say(reasons[body.error] || 'Could not pay; try again.');
}

$('join-button').addEventListener('click', join);
$('reserve-button').addEventListener('click', reserve);
$('pay-button').addEventListener('click', pay);
showSale();
