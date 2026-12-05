const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Ids in URLs are UUIDs; anything else cannot exist, so the page shows "not found" without asking the API. */
export function isUuid(value: string | undefined): value is string {
  return value !== undefined && UUID.test(value);
}
