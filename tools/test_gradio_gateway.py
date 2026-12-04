from unittest import TestCase
from unittest.mock import patch
import socket
from gradio_gateway import public_addresses, media


class PublicSpeechGatewayTest(TestCase):
    def test_connections_use_only_public_resolution_results(self):
        result = [(socket.AF_INET, socket.SOCK_STREAM, 6, "", (addr,443))
                  for addr in ("127.0.0.1","10.1.2.3","169.254.169.254","8.8.8.8")]
        with patch("socket.getaddrinfo", return_value=result):
            self.assertEqual([x[-1] for x in public_addresses("gradio.example",443)], [("8.8.8.8",443)])

    def test_playlist_uses_the_same_checked_gateway_for_each_media_request(self):
        sources=b'#EXTM3U\n#EXT-X-MAP:URI="init.mp4"\n#EXTINF:1.0,\npart.ts\n'
        playlist=media(sources,"https://gradio.example/app","stream/list.m3u8","/gateway/")
        self.assertIn(b'URI="/gateway/stream/init.mp4"',playlist)
        self.assertIn(b'\n/gateway/stream/part.ts\n',playlist)
        with self.assertRaises(ValueError):
            media(b"#EXTM3U\nhttp://localhost/private\n","https://gradio.example/app","stream/list.m3u8","/gateway/")
