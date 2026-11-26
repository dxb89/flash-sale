-- One admission step. Only the instance that sets the tick advances the cursor, by at most `step`, never past the
-- last position handed out, and never backwards. Returns the cursor, or -1 if another instance holds the tick.
-- KEYS: wr:tick, wr:admitted, wr:seq. ARGV: tickTtlMs, step.
if not redis.call('SET', KEYS[1], '1', 'NX', 'PX', ARGV[1]) then return -1 end
local a = tonumber(redis.call('GET', KEYS[2]) or '0')
local s = tonumber(redis.call('GET', KEYS[3]) or '0')
local n = math.min(a + tonumber(ARGV[2]), s)
if n > a then
  redis.call('SET', KEYS[2], n)
  return n
end
return a
