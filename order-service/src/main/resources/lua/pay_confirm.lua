-- Marks a hold paid (SPEC.md, Data model): if the hold matches, deletes it, removes its sale:holds member and sets
-- sale:paid:{userId}. Never touches stock. The ZREM is the same gate the release script uses, so a payment and a
-- release of one hold can never both win.
-- KEYS: sale:hold:{userId}, sale:holds, sale:paid:{userId}
-- ARGV: reservationId, userId, orderId
-- Returns 2 when this order is already recorded (a replay), 1 when paid now, 0 when the hold is gone (refund).
if redis.call('GET', KEYS[3]) == ARGV[3] then return 2 end
if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
if redis.call('ZREM', KEYS[2], ARGV[1] .. ':' .. ARGV[2]) == 0 then return 0 end
redis.call('DEL', KEYS[1])
redis.call('SET', KEYS[3], ARGV[3])
return 1
