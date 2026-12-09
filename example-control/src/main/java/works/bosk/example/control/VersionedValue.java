package works.bosk.example.control;

import works.bosk.Identifier;

/**
 * The value of an externally controlled resource, together with the revision at which it was
 * applied. The revision is the ETag used by conditional writes.
 */
public record VersionedValue(String value, Identifier revision) {
}
