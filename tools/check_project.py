"""Run the JVM, browser and Python suites, optionally against a dedicated catalogue database."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]


def check_dependencies():
    """Keep the numerical engine and rule implementation independent of controllers and JDBC."""
    domain = {"Vec", "Photometry", "Occultation", "SystemModel", "CatalogDetector", "Measurement",
              "ObservatoryBusiness", "ObservationEngine", "Exposure", "Seeing", "SurfaceTrack", "StepKind"}
    package = "moe.pentyum.evernight.agent.astro."
    lines = subprocess.check_output(
        ["jdeps", "--multi-release", "21", "-verbose:class", "-filter:none", "target/classes"],
        text=True, cwd=ROOT).splitlines()
    seen = set()
    violations = []
    for line in lines:
        fields = line.split()
        if len(fields) < 3 or fields[1] != "->":
            continue
        source, target = (fields[i].split("$")[0] for i in (0, 2))
        name = source.removeprefix(package)
        if name not in domain:
            continue
        seen.add(name)
        if (target.startswith(("java.sql.", "org.springframework.jdbc.", "jakarta.servlet.")) or
                target.startswith(package) and (target.endswith("Api") or
                target.removeprefix(package) in {"RunJournal", "WorldStore", "Population", "RunArchives"})):
            violations.append(f"{name} -> {target}")
    if violations or domain - seen:
        raise RuntimeError(f"领域依赖检查失败 {sorted(set(violations))}，未检测到的类 {sorted(domain - seen)}")
    print(f"领域依赖检查通过，共 {len(seen)} 个类", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", action="store_true", help="使用 ASTRO_TEST_DB_URL 指定的独立 MySQL 测试库")
    parser.add_argument("--offline", action="store_true", help="Maven 使用已有本地依赖")
    args = parser.parse_args()
    env = dict(os.environ, ASTRO_DB_TESTS="0")
    with tempfile.TemporaryDirectory(prefix="astro-tests-") as temp:
        if args.database:
            url = env.get("ASTRO_TEST_DB_URL", "")
            if not url.startswith("jdbc:mysql://") or url == env.get("ASTRO_DB_URL"):
                parser.error("请用 ASTRO_TEST_DB_URL 指定独立测试库的 JDBC 地址，测试会创建或升级表结构")
            env.update(ASTRO_DB_URL=url, ASTRO_DB_TESTS="1", ASTRO_MIGRATE="true",
                       ASTRO_DB_USER=env.get("ASTRO_TEST_DB_USER", "astro"),
                       ASTRO_DB_PASSWORD=env.get("ASTRO_TEST_DB_PASSWORD", ""),
                       VOLCENGINE_TTS_API_KEY="", ASTRO_REPLAY_WORKER="false")
            for name in ("ACCOUNT_HOME", "REPLAY_ROOT", "TTS_LIBRARY", "CODE_AUDIT_ROOT"):
                env["ASTRO_" + name] = str(Path(temp, name))

        def run(*cmd):
            subprocess.run(cmd, cwd=ROOT, env=env, check=True)

        run("mvn", *(["-o"] if args.offline else []), "test")
        check_dependencies()
        run("node", "--test", *sorted((ROOT / "src/test/js").glob("*.test.cjs")))
        for folder in ("client", "tools"):
            run(sys.executable, "-m", "unittest", "discover", "-s", folder)


if __name__ == "__main__":
    main()
