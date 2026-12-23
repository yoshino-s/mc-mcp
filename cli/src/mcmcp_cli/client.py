"""Stateless, auto-reconnecting HTTP MCP client for MC MCP Bridge."""

from __future__ import annotations

import base64
import json
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from .discovery import DiscoveredInstance, resolve_instance


class McMcpError(RuntimeError):
    """Structured error raised by the MC MCP CLI client."""

    def __init__(self, message: str, code: str = "ERROR", exit_code: int = 1, details: Any = None) -> None:
        super().__init__(message)
        self.code = code
        self.exit_code = exit_code
        self.details = details


@dataclass
class ToolCallOutput:
    data: Any
    images: list[tuple[str, bytes]]
    raw_content: list[dict[str, Any]]
    is_error: bool
    instance: DiscoveredInstance


class McMcpClient:
    """HTTP client speaking Streamable HTTP MCP (/mcp) + REST (/health, /tools, /screenshot.png)."""

    def __init__(
        self,
        url: str | None = None,
        host: str | None = None,
        port: int | None = None,
        token: str | None = None,
        timeout: float = 15.0,
        wait_seconds: float = 0.0,
    ) -> None:
        self.explicit_url = url
        self.explicit_host = host
        self.explicit_port = port
        self.explicit_token = token
        self.timeout = timeout
        self.wait_seconds = wait_seconds
        self._instance: DiscoveredInstance | None = None
        self._req_id = 0

    def ensure_instance(self, require_in_world: bool = False, refresh: bool = False) -> DiscoveredInstance:
        if self._instance is not None and not refresh:
            return self._instance
        inst = resolve_instance(
            explicit_url=self.explicit_url,
            explicit_host=self.explicit_host,
            explicit_port=self.explicit_port,
            explicit_token=self.explicit_token,
            wait_seconds=self.wait_seconds,
            require_in_world=require_in_world,
        )
        if inst is None:
            hint = (
                "No running MC MCP Bridge instance found. "
                "Start Minecraft with mc-mcp-bridge installed, pass --url/--port, or use `mcmcp wait`."
            )
            raise McMcpError(hint, code="NO_INSTANCE", exit_code=2)
        self._instance = inst
        return inst

    def _headers(self, inst: DiscoveredInstance, content_type: str | None = None) -> dict[str, str]:
        headers = {"Accept": "application/json"}
        if content_type:
            headers["Content-Type"] = content_type
        tok = self.explicit_token or inst.token
        if tok:
            headers["Authorization"] = f"Bearer {tok}"
        return headers

    def _http_json(self, method: str, path: str, body: dict[str, Any] | None = None, retry_rediscover: bool = True) -> Any:
        inst = self.ensure_instance()
        url = inst.url.rstrip("/") + path
        payload = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(
            url,
            data=payload,
            method=method,
            headers=self._headers(inst, "application/json" if payload is not None else None),
        )
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw.strip() else {}
        except urllib.error.HTTPError as e:
            err_body = ""
            try:
                err_body = e.read().decode("utf-8", errors="replace")
            except Exception:
                pass
            if e.code == 401:
                raise McMcpError("Unauthorized: set --token or MCMCP_TOKEN to match mcmcp.json authToken.", code="UNAUTHORIZED", exit_code=3) from e
            raise McMcpError(f"HTTP {e.code} from {url}: {err_body or e.reason}", code="HTTP_ERROR", exit_code=1) from e
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError) as e:
            if retry_rediscover and not self.explicit_url and self.explicit_port is None:
                self._instance = None
                return self._http_json(method, path, body=body, retry_rediscover=False)
            raise McMcpError(
                f"Failed to connect to Minecraft MCP server at {inst.url} ({e}). Game may have closed or restarted.",
                code="CONNECTION_FAILED",
                exit_code=2,
            ) from e

    def get_health(self) -> dict[str, Any]:
        return self._http_json("GET", "/health")

    def list_tools(self) -> dict[str, Any]:
        return self._http_json("GET", "/tools")

    def call_tool(self, name: str, arguments: dict[str, Any] | None = None) -> ToolCallOutput:
        """Invoke an MCP tool over Streamable HTTP POST /mcp using JSON-RPC 2.0."""
        inst = self.ensure_instance()
        self._req_id += 1
        rpc_body = {
            "jsonrpc": "2.0",
            "id": self._req_id,
            "method": "tools/call",
            "params": {
                "name": name,
                "arguments": {k: v for k, v in (arguments or {}).items() if v is not None},
            },
        }
        # Lost responses can follow a successful script or capture. Don't replay those on rediscovery.
        retry = name not in ("kubejs_eval", "spark_heap_summary")
        if name in ("spark_profiler", "observable_profile", "carpet_profile"):
            retry = (arguments or {}).get("action") in ("status", "analyze")
        resp = self._http_json("POST", "/mcp", body=rpc_body, retry_rediscover=retry)

        if "error" in resp and resp["error"] is not None:
            err = resp["error"]
            msg = err.get("message", str(err)) if isinstance(err, dict) else str(err)
            raise McMcpError(f"MCP error calling '{name}': {msg}", code="MCP_RPC_ERROR", exit_code=1, details=err)

        result = resp.get("result", {})
        is_error = bool(result.get("isError", False))
        content = result.get("content", [])
        if not isinstance(content, list):
            content = []

        texts: list[str] = []
        images: list[tuple[str, bytes]] = []
        for block in content:
            if not isinstance(block, dict):
                continue
            btype = block.get("type")
            if btype == "text":
                texts.append(str(block.get("text", "")))
            elif btype == "image" and block.get("data"):
                mime = str(block.get("mimeType", "image/png"))
                images.append((mime, base64.b64decode(block["data"])))

        parsed_data: Any = None
        if len(texts) == 1:
            try:
                parsed_data = json.loads(texts[0])
            except json.JSONDecodeError:
                parsed_data = texts[0]
        elif len(texts) > 1:
            parsed_data = texts
        else:
            parsed_data = {}

        if is_error:
            msg = parsed_data if isinstance(parsed_data, str) else json.dumps(parsed_data, ensure_ascii=False)
            raise McMcpError(msg, code="TOOL_ERROR", exit_code=1, details=parsed_data)

        return ToolCallOutput(
            data=parsed_data,
            images=images,
            raw_content=content,
            is_error=is_error,
            instance=inst,
        )

    def save_images(self, images: list[tuple[str, bytes]], out_path: str | Path) -> str | None:
        if not images:
            return None
        path = Path(out_path).expanduser().resolve()
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(images[0][1])
        return str(path)
