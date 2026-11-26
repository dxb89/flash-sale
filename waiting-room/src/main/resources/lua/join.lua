-- Gives a user a queue position once; a rejoin returns the same one.
-- KEYS: wr:seq, wr:users. ARGV: userId.
local p = redis.call('HGET', KEYS[2], ARGV[1])
if p then return tonumber(p) end
p = redis.call('INCR', KEYS[1])
redis.call('HSET', KEYS[2], ARGV[1], p)
return p
