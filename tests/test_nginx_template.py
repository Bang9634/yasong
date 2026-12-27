"""Static checks for the reference Nginx template in deployment/nginx."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parent.parent
TEMPLATE = ROOT / "deployment/nginx/yasongmuseum.conf"

# Every header the app's RemoteIpValve or request handling reads from a trusted proxy.
REQUIRED_HEADERS = {
    "Host": "$host",
    "X-Forwarded-For": "$remote_addr",
    "X-Forwarded-Proto": "$scheme",
    "X-Forwarded-Host": "$host",
    "X-Forwarded-Port": "$server_port",
}


def directives(text):
    lines = (line.split("#", 1)[0].strip() for line in text.splitlines())
    return [line for line in lines if line]


def blocks(lines):
    """Return (header, body directives) for every block; body excludes nested blocks."""
    found = []
    stack = []
    for line in lines:
        if line.endswith("{"):
            stack.append((line[:-1].strip(), []))
        elif line == "}":
            header, body = stack.pop()
            found.append((header, body))
        elif stack:
            stack[-1][1].append(line)
    return found


def proxy_headers(body):
    headers = {}
    for line in body:
        match = re.match(r"proxy_set_header\s+(\S+)\s+(.+);$", line)
        if match:
            headers[match.group(1)] = match.group(2).strip()
    return headers


class NginxTemplateTest(unittest.TestCase):
    def setUp(self):
        self.lines = directives(TEMPLATE.read_text())
        self.blocks = blocks(self.lines)
        self.proxy_locations = [
            (header, body) for header, body in self.blocks
            if header.startswith("location") and any(line.startswith("proxy_pass ") for line in body)
        ]

    def test_every_proxied_location_overwrites_forwarding_headers(self):
        self.assertGreaterEqual(len(self.proxy_locations), 6)
        for header, body in self.proxy_locations:
            with self.subTest(location=header):
                self.assertEqual(
                    {name: value for name, value in proxy_headers(body).items() if name in REQUIRED_HEADERS},
                    REQUIRED_HEADERS,
                )

    def test_client_supplied_forwarded_for_is_not_appended(self):
        self.assertFalse([line for line in self.lines if "$proxy_add_x_forwarded_for" in line])
        self.assertFalse([line for line in self.lines if "$http_x_forwarded" in line])

    def test_upstream_is_the_loopback_application_port(self):
        for header, body in self.proxy_locations:
            for line in body:
                if line.startswith("proxy_pass "):
                    self.assertRegex(line, r"^proxy_pass http://(localhost|127\.0\.0\.1):8080[/;]")

    def test_proxy_pass_appears_only_in_locations(self):
        location_bodies = [body for header, body in self.blocks if header.startswith("location")]
        in_locations = sum(line.startswith("proxy_pass ") for body in location_bodies for line in body)
        total = sum(line.startswith("proxy_pass ") for line in self.lines)
        self.assertEqual(in_locations, total)


if __name__ == "__main__":
    unittest.main()
