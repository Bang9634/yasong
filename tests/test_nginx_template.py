"""Static checks for the reference Nginx template in deployment/nginx."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parent.parent
TEMPLATE = ROOT / "deployment/nginx/yasongmuseum.conf"


def directives(text):
    return [line.split("#", 1)[0].strip() for line in text.splitlines() if line.split("#", 1)[0].strip()]


class NginxTemplateTest(unittest.TestCase):
    def setUp(self):
        self.lines = directives(TEMPLATE.read_text())

    def test_forwarded_for_is_set_from_the_connection_address(self):
        forwarded = [line for line in self.lines if re.match(r"proxy_set_header\s+X-Forwarded-For\b", line)]
        self.assertTrue(forwarded)
        for line in forwarded:
            self.assertEqual(line, "proxy_set_header X-Forwarded-For $remote_addr;")

    def test_client_supplied_forwarded_for_is_not_appended(self):
        self.assertFalse([line for line in self.lines if "$proxy_add_x_forwarded_for" in line])
        self.assertFalse([line for line in self.lines if "$http_x_forwarded_for" in line])

    def test_upstream_is_the_loopback_application_port(self):
        upstreams = [line for line in self.lines if line.startswith("proxy_pass ")]
        self.assertTrue(upstreams)
        for line in upstreams:
            self.assertRegex(line, r"^proxy_pass http://(localhost|127\.0\.0\.1):8080[/;]")


if __name__ == "__main__":
    unittest.main()
