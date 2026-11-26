-- The stock gate (SPEC.md, Data model). Atomic: no other command runs between the checks and the writes.
-- KEYS: sale:stock, sale:hold:{userId}, sale:holds, sale:paid:{userId}, sale:idem:{userId}:{idempotencyKey}
-- ARGV: reservationId, userId, ttlMs, nowMs
-- Returns {2, prior} replay, {1, r} reserved, {0} sold out, {-1, holdId:expiresAtMs} already holds, {-2} already paid.
local prior = redis.call('GET', KEYS[5])
if prior then return {2, prior} end
if redis.call('EXISTS', KEYS[4]) == 1 then return {-2} end
local h = redis.call('GET', KEYS[2])
if h then
  local e = redis.call('ZSCORE', KEYS[3], h .. ':' .. ARGV[2])
  return {-1, h .. ':' .. (e or '')}
end
local s = tonumber(redis.call('GET', KEYS[1]) or '0')
if s <= 0 then return {0} end
local exp = tonumber(ARGV[4]) + tonumber(ARGV[3])
local r = ARGV[1] .. ':' .. string.format('%d', exp)
redis.call('DECR', KEYS[1])
redis.call('SET', KEYS[2], ARGV[1], 'PX', ARGV[3])
redis.call('ZADD', KEYS[3], exp, ARGV[1] .. ':' .. ARGV[2])
redis.call('SET', KEYS[5], r, 'PX', ARGV[3])
return {1, r}
