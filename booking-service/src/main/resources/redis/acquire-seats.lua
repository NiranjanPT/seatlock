-- Lock ALL seats of one hold, or NONE (runs atomically: Redis executes a script without interleaving other commands).
--   KEYS    one lock key per seat, e.g. seat:{<showId>}:A7
--   ARGV[1] the holdId, stored as every key's value so only this hold can release them later
--   ARGV[2] time-to-live in seconds: a lock disappears on its own if the hold is never confirmed or released
-- Returns the keys that are already locked (nothing was set), or an empty list (every key was set).
local taken = {}
for _, key in ipairs(KEYS) do
  if redis.call('EXISTS', key) == 1 then
    table.insert(taken, key)
  end
end
if #taken > 0 then
  return taken
end
for _, key in ipairs(KEYS) do
  -- NX is redundant inside the script (we just checked) but states the intent: never overwrite another hold's lock
  redis.call('SET', key, ARGV[1], 'NX', 'EX', ARGV[2])
end
return taken
