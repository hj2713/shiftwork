# Working in `runner/`

- **What it is**: Zero-dependency Node.js 22+ local runner (`runner/src/`) that pairs a device, claims eligible runs over HTTP, and executes them via Codex/API providers. See [README.md](README.md) for pairing and macOS `Shiftwork Helper.app` details.
- **Key files (`runner/src/`)**:
  - `cli.mjs`, `worker.mjs`, `helper.mjs` (runner lifecycle & pairing)
  - `providers.mjs`, `acp-host.mjs`, `acp-engines.mjs`, `shiftwork-mcp.mjs` (provider & ACP/MCP execution)
  - `sandbox.mjs`, `workspace.mjs`, `protocol.mjs`, `web-preview-verifier.mjs`
- **Testing**: Run `npm --prefix runner test` from repo root (or `node --test runner/test/<file>.test.mjs` for a single file).
- **Search hygiene**: Search only `runner/src/` and `runner/test/`; never scan `runner/Shiftwork Helper.app/`.
