-- Reads stock, active holds and paid together, so the stock invariant is measured at one instant (read-only).
-- KEYS: sale:stock, sale:holds, sale:paid-count
return {tonumber(redis.call('GET', KEYS[1]) or '0'), redis.call('ZCARD', KEYS[2]),
  tonumber(redis.call('GET', KEYS[3]) or '0')}
