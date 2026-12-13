---
trigger: always_on
description: Automatically manage the GridSync frontend development server.
---

# GridSync Development Server Rules

## Frontend configuration
- Repository root contains the frontend in `frontend/`.
- The Vite package.json is located at `frontend/package.json`.
- Never execute frontend npm commands from the repository root.

## Development server management
- Whenever the user asks to run, preview, test, or work on the frontend, ensure the Vite development server is running.
- First check whether the server is already running before starting another instance.
- If it is not running, start it from the frontend directory using:
  `npm run dev -- --host 127.0.0.1`
- Run it as a persistent background task, not a short-lived foreground command.
- Wait for the Vite ready message and verify the HTTP endpoint.
- Keep the server alive throughout the development session.
- Do not repeatedly restart a healthy server.
- Do not run npm install unnecessarily. Only install dependencies when needed.
- If startup fails, inspect the actual error and fix the underlying issue.
- Never report successful startup without verifying it.
