-- Compare-and-delete: free only the locks that still belong to this hold.
--   KEYS    one lock key per seat
--   ARGV[1] the holdId
-- A plain DEL could free a lock that expired and was then taken by ANOTHER hold; checking the value first, inside one
-- atomic script, makes that impossible.
-- Returns how many keys were deleted.
local released = 0
for _, key in ipairs(KEYS) do
  if redis.call('GET', key) == ARGV[1] then
    redis.call('DEL', key)
    released = released + 1
  end
end
return released
