import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[2] / 'main' / 'python'))
import jsonpath


class JsonPathCompatibilityTest(unittest.TestCase):
    def test_existing_jsonpath_interface(self):
        self.assertEqual([1, 2], jsonpath.jsonpath({'items': [{'id': 1}, {'id': 2}]}, '$.items[*].id'))


if __name__ == '__main__':
    unittest.main()
