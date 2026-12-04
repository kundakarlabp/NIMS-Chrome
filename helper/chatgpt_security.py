"""Shared local secret for the helper and its separate MCP virtual environment."""
from __future__ import annotations

import os
import secrets
from pathlib import Path


def get_local_token() -> str:
    """Share one local-only secret between helper and MCP processes."""
    configured = os.getenv("NIMS_CHATGPT_LOCAL_TOKEN", "").strip()
    if len(configured) >= 32:
        return configured
    token_file = Path(os.getenv(
        "NIMS_CHATGPT_TOKEN_FILE",
        str(Path.home() / ".nims-chatgpt-token"),
    )).expanduser()
    try:
        value = token_file.read_text(encoding="utf-8").strip()
        if len(value) >= 32:
            return value
    except FileNotFoundError:
        pass
    token_file.parent.mkdir(parents=True, exist_ok=True)
    generated = secrets.token_urlsafe(48)
    try:
        fd = os.open(str(token_file), os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(generated + "\n")
        try:
            os.chmod(token_file, 0o600)
        except OSError:
            pass
        return generated
    except FileExistsError:
        value = token_file.read_text(encoding="utf-8").strip()
        if len(value) < 32:
            raise RuntimeError("Local NIMS ChatGPT token file is invalid")
        return value
