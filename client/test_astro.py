"""Exercise the downloadable client against a local HTTP server, including lost responses."""
import hashlib
import io
import os
from unittest.mock import patch
import json
import zipfile
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest

CLIENT = Path(__file__).with_name("astro.py").resolve()


class ClientTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.work = Path(directory.name)
        env = patch.dict(os.environ, ASTRO_ALLOW_HTTP="1")
        env.start()
        self.addCleanup(env.stop)
        self.pvp = False
        self.fits = None
        self.corrupt = False
        self.actions = []
        self.replies = {}
        self.reject = False
        self.disconnect = False
        self.join_keys = []
        test = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def answer(self, code, body):
                payload = json.dumps(body).encode()
                self.send_response(code)
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

            def do_POST(self):
                test.assertEqual(test.guide,self.headers.get("X-Astro-Guide-URL"))
                action = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                if self.path == "/api/agent/runs" and self.headers["Authorization"] == "Bearer demo-key":
                    test.assertEqual("demo-game",self.headers.get("X-Astro-Game"))
                    test.join_keys.append(self.headers.get("Idempotency-Key"))
                    if test.disconnect:
                        test.disconnect = False
                        self.connection.close()
                        return
                    self.answer(200, {"runId": "demo-run", "replayUrl": "/archives?run=demo-run", "stationRule": {"management": {"pvp": test.pvp}}, **action})
                    return
                if self.path != ("/api/agent/pvp" if test.pvp else "/api/agent/steps") or self.headers["Authorization"] != "Bearer demo-key":
                    self.answer(401, {"error": "wrong credentials"})
                    return
                test.assertEqual("demo-run",self.headers.get("X-Astro-Run"))
                key = self.headers["Idempotency-Key"]
                test.actions.append((key, action))
                if test.reject:
                    self.answer(413 if test.reject == "large" else 422, {"error": "rejected"})
                    return
                if key not in test.replies:
                    if test.pvp:
                        test.replies[key] = {"orderId": key, "type": action["type"], "status": "queued"}
                    else:
                        test.replies[key] = {"step": len(test.replies) + 1, "type": action["type"]}
                        if test.fits:
                            test.replies[key]["observation"] = {"image": {
                                "sha256": hashlib.sha256(test.fits).hexdigest(), "bytes": len(test.fits)}}
                if test.disconnect:
                    test.disconnect = False
                    self.close_connection = True
                    return
                self.answer(200, test.replies[key])

            def do_PUT(self):
                test.assertEqual("/api/agent/code-audit", self.path)
                test.assertEqual("demo-run", self.headers["X-Astro-Run"])
                test.assertEqual("Bearer demo-key", self.headers["Authorization"])
                test.assertEqual("application/zip", self.headers["Content-Type"])
                test.audit = self.rfile.read(int(self.headers["Content-Length"]))
                self.answer(200, {"runId": "demo-run", "uploaded": True, "bytes": len(test.audit),
                                  "sha256": hashlib.sha256(test.audit).hexdigest()})

            def do_GET(self):
                test.assertEqual(test.guide,self.headers.get("X-Astro-Guide-URL"))
                if self.path.startswith("/api/agent/image") and test.fits:
                    test.assertEqual("Bearer demo-key", self.headers["Authorization"])
                    test.assertEqual("demo-run", self.headers["X-Astro-Run"])
                    self.send_response(200)
                    self.send_header("Content-Type", "application/fits")
                    self.send_header("Content-Length", str(len(test.fits)))
                    self.send_header("X-Observation-Step", "1")
                    self.send_header("X-Image-SHA256", hashlib.sha256(test.fits).hexdigest())
                    self.end_headers()
                    self.wfile.write(test.fits[:-1] + b"!" if test.corrupt else test.fits)
                    return
                if self.path.startswith("/api/agent/pvp?"):
                    self.answer(200, {"stage": "active", "turn": "turn-7", "cursor": 5, "events": []})
                    return
                if self.path.startswith("/api/agent/rules?topic="):
                    test.assertEqual("Bearer demo-key",self.headers.get("Authorization"))
                    test.assertEqual("demo-run",self.headers.get("X-Astro-Run"))
                    pages = {"overview": {"title": "本局规则", "lines": ["允许移动"], "topics": {"seeing": "台址条件"}},
                             "seeing": {"title": "台址条件", "lines": ["15°"]}}
                    page = pages.get(self.path.split("=", 1)[1])
                    self.answer(200 if page else 404, page or {"error": "本局没有该主题"})
                    return
                if self.headers["Authorization"] == "Bearer demo-key" and self.path in ("/api/agent/run", "/api/agent/catalog"):
                    self.answer(200, {"runId": "demo-run", "steps": len(test.replies)})
                else:
                    self.answer(401, {})

        server = HTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(server.server_close)
        server_thread = threading.Thread(target=server.serve_forever, daemon=True)
        server_thread.start()
        self.addCleanup(server_thread.join)
        self.addCleanup(server.shutdown)
        self.guide = f"http://127.0.0.1:{server.server_port}/api/agent/AGENT.md"

    def invoke(self, *args, ok=True):
        result = subprocess.run([sys.executable, str(CLIENT), *args], cwd=self.work, text=True,
                                encoding="utf-8", capture_output=True, timeout=15)
        if ok:
            self.assertEqual(0, result.returncode, result.stderr)
            return json.loads(result.stdout)
        self.assertNotEqual(0, result.returncode)
        return result.stderr

    def join(self):
        joined = self.invoke("join", "--guide", self.guide, "--api-key", "demo-key", "--game", "demo-game", "--name", "A",
                             "--harness", "test", "--model", "model")
        self.assertEqual("demo-run", joined["runId"])
        self.assertEqual("/archives?run=demo-run", joined["replayUrl"])

    def test_image_download_and_retry_do_not_reexpose_or_overwrite(self):
        self.join()
        self.fits = b"SIMPLE  =".ljust(2880)
        for name in ("thought", "reason"):
            (self.work / (name+".txt")).write_text("测光", encoding="utf-8")
        self.corrupt = True
        result = self.invoke("observe")
        self.assertIn("image --step 1", result["downloadError"])
        self.assertFalse((self.work / "observation-1.fits").exists())
        self.corrupt = False
        self.assertEqual("observation-1.fits", self.invoke("image", "--step", "1")["file"])
        self.assertEqual(self.fits, (self.work / "observation-1.fits").read_bytes())
        self.assertEqual(1, self.invoke("image")["step"])
        self.assertIn("已存在", self.invoke("image", "--output", "reason.sent.txt", ok=False))
        self.assertEqual("测光", (self.work / "reason.sent.txt").read_text(encoding="utf-8"))
        self.assertEqual(len(self.actions), 1)
        self.assertNotIn("pending", json.loads((self.work / ".astro-run.json").read_text()))

    def test_pvp_uses_sealed_actions_and_recovers_a_lost_receipt(self):
        self.pvp = True
        self.join()
        self.assertEqual("turn-7", self.invoke("pvp", "inbox")["turn"])
        (self.work / "thought.txt").write_text("测量", encoding="utf-8")
        (self.work / "reason.txt").write_text("等待收光", encoding="utf-8")
        self.disconnect = True
        self.invoke("observe", "--t", "1000", "--exposure-seconds", "30", ok=False)
        before = self.actions[-1]
        self.assertEqual("queued", self.invoke("retry")["status"])
        self.assertEqual(before, self.actions[-1])
        self.assertEqual("turn-7", before[1]["turn"])
        self.assertEqual("observation", before[1]["action"]["type"])
        self.assertTrue((self.work / "reason.sent.txt").exists())
        self.invoke("pvp", "request", "--site", "someone/1")
        self.assertEqual({"type": "request", "turn": "turn-7", "site": "someone/1"}, self.actions[-1][1])

    def test_http_requires_explicit_opt_in_even_for_saved_runs(self):
        with patch.dict(os.environ, ASTRO_ALLOW_HTTP="0"):
            self.assertIn("HTTPS", self.invoke("resume", "--guide", self.guide, "--run-id", "demo-run",
                                               "--api-key", "demo-key", ok=False))
        self.join()
        with patch.dict(os.environ, ASTRO_ALLOW_HTTP="0"):
            self.assertIn("HTTPS", self.invoke("status", ok=False))

    def test_oversize_rejection_allows_editing_and_resubmission(self):
        self.join()
        path = self.work / "note.txt"
        path.write_text("🌙" * 2501, encoding="utf-8")
        self.assertIn("5000", self.invoke("note", ok=False))
        self.assertFalse(self.actions)
        path.write_text("short", encoding="utf-8")
        self.reject = "large"
        self.assertIn("413", self.invoke("note", ok=False))
        self.reject = False
        path.write_text("fixed", encoding="utf-8")
        self.assertEqual(1, self.invoke("note")["step"])
        self.assertNotEqual(self.actions[0][0], self.actions[1][0])

    def test_registration_retry_recovers_the_original_idempotency_key(self):
        self.disconnect = True
        self.invoke("join", "--guide", self.guide, "--api-key", "demo-key", "--game", "demo-game",
                    "--name", "A", "--harness", "test", "--model", "model", ok=False)
        self.assertEqual("demo-run", self.invoke("retry")["runId"])
        self.assertTrue(self.join_keys[0])
        self.assertEqual([self.join_keys[0]] * 2, self.join_keys)
        self.assertEqual("demo-run", self.invoke("status")["runId"])

    def test_observe_then_file_only_notes_and_conclusions(self):
        self.join()
        (self.work / "thought.txt").write_bytes("观测 Δ\r\n\r\n复测".encode("utf-8-sig"))
        (self.work / "reason.txt").write_bytes("更换站点\r\n复测#2.10".encode("utf-16"))
        (self.work / "备注.txt").write_text("备注。", encoding="utf-8")
        self.invoke("observe", "--band", "v", "--exposure-seconds", "7.125", "--radius", "7", "--bearing-deg", "90", "--distance-km", "100", "--file", "备注.txt")
        self.assertEqual({"type": "observation", "band": "V", "exposureSeconds": 7.125, "radius": 7, "thought": "观测 Δ\n\n复测", "reason": "更换站点\n复测#2.10",
                          "move": {"bearingDeg": 90, "distanceKm": 100}, "text": "备注。"}, self.actions[-1][1])
        for name in ("thought", "reason", "备注"):
            self.assertTrue((self.work / (name + ".sent.txt")).is_file())
            self.assertFalse((self.work / (name + ".txt")).exists())
        for cmd in ("note", "conclusion", "final"):
            self.invoke(cmd, "命令行正文", ok=False)
            self.invoke(cmd, ok=False)
            name = "我的笔记" if cmd == "note" else cmd
            body = "第一段\n\n第二段，引用 #1.3。"
            (self.work / (name + ".txt")).write_text(body, encoding="utf-8")
            self.invoke(cmd, *(("--file", name + ".txt") if cmd == "note" else ()))
            self.assertEqual({"type": cmd, "text": body}, self.actions[-1][1])
            self.assertEqual(body, (self.work / (name + ".sent.txt")).read_text(encoding="utf-8"))
        self.assertEqual(4, len(self.actions))
        self.assertEqual(4, self.invoke("catalog")["steps"])

    def test_rules_read_only_the_requested_topic_using_the_run_credentials(self):
        self.join()
        for args, expected in (([], "rules seeing"), (["seeing"], "15°")):
            result = subprocess.run([sys.executable, str(CLIENT), "rules", *args], cwd=self.work,
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn(expected, result.stdout)
        self.assertIn("404",self.invoke("rules", "operations", ok=False))
        self.assertEqual([],self.actions)

    def test_site_operations_send_reasons_and_remote_site_identifiers(self):
        self.join()
        for cmd, fields in ((["build-site", "--telescope", "wide", "--survey-step", "3"], {"type": "build_site", "telescope": "wide", "surveyStep": 3}),
                            (["equip", "--site", "2", "--telescope", "deep", "--t", "10"],
                             {"type": "equip", "siteId": 2, "telescope": "deep", "t": 10}),
                            (["observe", "--site", "2", "--band", "BP"],
                             {"type": "observation", "siteId": 2, "band": "BP"})):
            for name in ("thought", "reason"):
                (self.work/(name+".txt")).write_text(name)
            self.invoke(*cmd)
            self.assertEqual(self.actions[-1][1], dict(fields, thought="thought", reason="reason"))

    def test_analysis_upload_keeps_relative_names_and_excludes_local_state(self):
        self.join()
        source = self.work / "分析"
        source.mkdir()
        (source / "data.json").write_text("[]")
        (self.work / ".env").write_text("TEST=value")
        self.invoke("upload-audit", ".", "分析")
        with zipfile.ZipFile(io.BytesIO(self.audit)) as archive:
            self.assertEqual(archive.namelist(), ["分析/data.json"])
            self.assertEqual(b"[]", archive.read("分析/data.json"))
        original = self.audit
        (self.work / "审计.zip").write_bytes(original)
        self.invoke("upload-audit", "--zip", "审计.zip")
        self.assertEqual(original, self.audit)

    def test_rejection_keeps_draft_and_uncertain_commit_retries_exact_payload(self):
        self.invoke("resume", "--guide", self.guide, "--api-key", "demo-key", "--run-id", "demo-run")
        path = self.work / "note.txt"
        path.write_text(" ", encoding="utf-8")
        self.invoke("note", ok=False)
        self.assertEqual([], self.actions)
        path.write_text("草稿一", encoding="utf-8")
        self.reject = True
        self.assertIn("422", self.invoke("note", ok=False))
        self.assertTrue(path.exists())
        self.assertFalse(path.with_suffix(".sent.txt").exists())
        self.reject = False
        self.disconnect = True
        original = "草稿二\n\n证据。"
        path.write_text(original, encoding="utf-8")
        self.invoke("note", ok=False)
        path.write_text("后续观测", encoding="utf-8")
        self.invoke("note", ok=False)
        self.assertEqual(2, len(self.actions))
        self.assertEqual(1, self.invoke("retry")["step"])
        self.assertEqual(self.actions[-2], self.actions[-1])
        self.assertEqual(original, self.actions[-1][1]["text"])
        self.assertEqual("后续观测", path.read_text(encoding="utf-8"))
        self.assertEqual(2, self.invoke("note")["step"])
        self.assertEqual(2, self.invoke("status")["steps"])


if __name__ == "__main__":
    unittest.main()
