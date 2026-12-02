"""Contract tests for the Python search and read demo; no network required."""
import io
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import Mock

from skillhub_client import SkillHubClient
from example_usage import demo_read


class SearchContractTests(unittest.TestCase):
    def setUp(self):
        self.session = Mock()
        self.client = SkillHubClient('https://example.invalid/hub', session=self.session)

    def test_search_uses_keyword_namespace_and_zero_based_api_page(self):
        data = {'items': [], 'total': 0, 'page': 1, 'size': 5}
        self.session.get.return_value.json.return_value = {'code': 0, 'data': data}
        self.assertEqual(self.client.search('邮件', 'team', page=2, size=5), data)
        call = self.session.get.call_args
        self.assertEqual(call.args[0], 'https://example.invalid/hub/api/web/skills')
        self.assertEqual(call.kwargs['params'], {'q': '邮件', 'namespace': 'team', 'page': 1, 'size': 5})

    def test_default_page_maps_to_first_api_page(self):
        self.client.search()
        self.assertEqual(self.session.get.call_args.kwargs['params'], {'page': 0, 'size': 20})

    def test_invalid_pagination_does_not_send_request(self):
        for key in ('page', 'size'):
            for value in (0, -1, True, 1.5, '2'):
                with self.subTest(key=key, value=value):
                    with self.assertRaises(ValueError):
                        self.client.search(**{key: value})
        self.session.get.assert_not_called()

    def test_native_search_shape_completes_demo(self):
        client = Mock(base_url='https://example.invalid')
        client.search.return_value = {'items': [{
            'namespace': 'team', 'slug': 'email-helper', 'downloadCount': 12,
            'publishedVersion': {'version': '1.2.3'},
            'headlineVersion': {'version': '2.0.0-preview'},
        }]}
        client.resolve.return_value = {'version': '1.2.3'}
        with tempfile.TemporaryDirectory() as d:
            package = Path(d)/'package.zip'; package.write_bytes(b'zip')
            client.download.return_value = str(package)
            output = io.StringIO()
            with redirect_stdout(output):
                demo_read(client)
        self.assertIn('team/email-helper  v1.2.3  (12 downloads)', output.getvalue())
        self.assertNotIn('2.0.0-preview', output.getvalue())
        client.resolve.assert_called_once_with('team', 'email-helper')
        client.download.assert_called_once_with('team', 'email-helper', version='1.2.3')

    def test_empty_results_do_not_download(self):
        client = Mock(); client.search.return_value = {'items': []}
        with redirect_stdout(io.StringIO()): demo_read(client)
        client.resolve.assert_not_called()
        client.download.assert_not_called()


if __name__ == '__main__': unittest.main()
