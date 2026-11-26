-- Returns a held unit to stock at most once (SPEC.md, Data model): the ZREM from sale:holds is the gate, so a double
-- release, a race with payment, or a hold whose key already expired by TTL cannot inflate stock.
-- KEYS: sale:stock, sale:hold:{userId}, sale:holds
-- ARGV: reservationId, userId
-- Returns 1 when this call released the unit, 0 when it was already released or paid.
-- A member still in sale:holds always holds a unit, so it always goes back. The hold key goes only if it is this
-- reservation's: after a TTL expiry the user may already hold a newer one, which stays.
if redis.call('ZREM', KEYS[3], ARGV[1] .. ':' .. ARGV[2]) == 0 then return 0 end
if redis.call('GET', KEYS[2]) == ARGV[1] then redis.call('DEL', KEYS[2]) end
redis.call('INCR', KEYS[1])
return 1
