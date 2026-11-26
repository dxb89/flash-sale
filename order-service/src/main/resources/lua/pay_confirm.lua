-- Marks a hold paid (SPEC.md, Data model): if the hold matches, deletes it, removes its sale:holds member and sets
-- sale:paid:{userId} to the reservation id (the order id is derived from it). Never touches stock. The ZREM is the same gate the release script uses, so a payment and a
-- release of one hold can never both win.
-- KEYS: sale:hold:{userId}, sale:holds, sale:paid:{userId}, sale:paid-count
-- ARGV: reservationId, userId
-- Returns 2 when this reservation is already paid (a replay), 1 when paid now, 0 when the hold is gone (refund).
if redis.call('GET', KEYS[3]) == ARGV[1] then return 2 end
if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
if redis.call('ZREM', KEYS[2], ARGV[1] .. ':' .. ARGV[2]) == 0 then return 0 end
redis.call('DEL', KEYS[1])
redis.call('SET', KEYS[3], ARGV[1])
redis.call('INCR', KEYS[4])
return 1
