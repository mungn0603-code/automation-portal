"""Regression checks for PostgreSQL CHECK rendering and COPY data preservation."""
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    "pgops", Path(__file__).resolve().parents[2] / "ops/postgres.py")
pg = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pg)


class FingerprintTests(unittest.TestCase):
    old = (b"    CONSTRAINT c CHECK (((status)::text = ANY "
           b"((ARRAY['TODO'::character varying, 'DONE'::character varying])::text[])))\n")
    restored = (b"    CONSTRAINT c CHECK (((status)::text = ANY "
                b"(ARRAY[('TODO'::character varying)::text, ('DONE'::character varying)::text])))\n")

    def test_equivalent_check_literal_casts(self):
        self.assertEqual(pg.sql_fingerprint(self.old), pg.sql_fingerprint(self.restored))

    def test_changed_allowed_value_is_detected(self):
        self.assertNotEqual(pg.sql_fingerprint(self.old),
                            pg.sql_fingerprint(self.restored.replace(b"DONE", b"REVIEWED")))

    def test_copy_payload_is_not_normalized(self):
        prefix = b"COPY public.example (memo) FROM stdin;\n"
        self.assertNotEqual(pg.sql_fingerprint(prefix + self.old + b"\\.\n"),
                            pg.sql_fingerprint(prefix + self.restored + b"\\.\n"))

    def test_quoted_literal_contents_are_preserved(self):
        old = self.old.replace(b"TODO", b"O''Brien, TODO")
        restored = self.restored.replace(b"TODO", b"O''Brien, TODO")
        self.assertEqual(pg.sql_fingerprint(old), pg.sql_fingerprint(restored))
        self.assertNotEqual(pg.sql_fingerprint(old), pg.sql_fingerprint(
            restored.replace(b"O''Brien", b"Other")))


if __name__ == "__main__":
    unittest.main()
