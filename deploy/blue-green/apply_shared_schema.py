#!/usr/bin/env python3
"""Check or install the four Blue/Green tables using MySQL client credentials."""
import argparse
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
CHECK = ROOT / "backend/src/main/resources/blue-green/shared-schema-check.sql"
DDL = Path(__file__).with_name("shared-schema.sql")


def check_or_apply(mysql, verify_only=False):
    def execute(sql):
        return subprocess.run(mysql, input=sql, text=True, check=True, stdout=subprocess.PIPE).stdout

    result = execute(CHECK.read_text()).splitlines()
    if result and (verify_only or any(not line.startswith("MISSING ") for line in result)):
        raise ValueError("\n".join(result))
    if result:
        # Each MySQL DDL statement commits independently. Preserve completed tables on failure.
        execute(DDL.read_text())
        result = execute(CHECK.read_text()).splitlines()
        if result:
            raise ValueError("\n".join(result))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", required=True)
    parser.add_argument("--login-path", required=True, help="Protected client login configured with mysql_config_editor")
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    mysql = ["mysql", "--no-defaults", f"--login-path={args.login_path}", f"--database={args.database}",
             "--batch", "--raw", "--skip-column-names", "--skip-force"]
    try:
        check_or_apply(mysql, args.verify_only)
    except (ValueError, OSError) as failure:
        parser.exit(1, f"Shared schema check failed.\n{failure}\n")
    except subprocess.CalledProcessError:
        parser.exit(1, "MySQL rejected a statement. Review the error and rerun after correcting the cause.\n")
    print("Blue/Green shared schema verified.")


if __name__ == "__main__":
    main()
