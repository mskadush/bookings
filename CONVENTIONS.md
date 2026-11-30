# Conventions

- No fallback values for config in code. A missing setting fails at build or boot.
  Settings live in config files (`application.conf`, `.env`, `web/*/.env.*`, `scripts/local.env`), never as
  `?? 'x'`, `?: "x"`, `getOrDefault` or `${VAR:-x}` in code. State that is not config (an empty session, a generated id) is not covered.
