import unittest

from manifest_requirements import validate_manifest_requirements


class ManifestRequirementsTest(unittest.TestCase):
    def test_accepts_folded_headers_and_quoted_version_ranges(self):
        validate_manifest_requirements(
            'Manifest-Version: 1.0\r\nImport-Package: com.example.one;version="[1.0,2.0)",\r\n'
            ' com.example.two;version="[2.0,3.0)"\r\n'
            'Require-Bundle: org.eclipse.core.runtime,org.eclipse.ui\r\n')

    def test_rejects_a_repeated_package_with_different_attributes(self):
        with self.assertRaisesRegex(ValueError, "Duplicate import-package component: com.example.one"):
            validate_manifest_requirements(
                'Import-Package: com.example.one;version="[1.0,2.0)",com.example.one\n')

    def test_checks_secondary_package_names_in_a_grouped_clause(self):
        with self.assertRaisesRegex(ValueError, "Duplicate import-package component: com.example.two"):
            validate_manifest_requirements(
                'Import-Package: com.example.one;com.example.two;version = "1.0",com.example.two\n')

    def test_rejects_case_insensitive_duplicate_headers(self):
        with self.assertRaisesRegex(ValueError, "Duplicate bundle manifest header"):
            validate_manifest_requirements('Import-Package: com.example.one\nimport-package: com.example.two\n')

    def test_rejects_repeated_export_or_required_bundle(self):
        for header in ["Export-Package", "Require-Bundle"]:
            with self.subTest(header=header), self.assertRaisesRegex(ValueError, "Duplicate"):
                validate_manifest_requirements(header + ": com.example.one,com.example.one\n")

    def test_rejects_an_unclosed_quoted_attribute(self):
        with self.assertRaises(ValueError):
            validate_manifest_requirements('Import-Package: com.example.one;version="1.0\n')


if __name__ == "__main__":
    unittest.main()
