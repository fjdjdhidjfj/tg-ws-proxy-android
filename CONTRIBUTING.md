# Contributing

1. Fork the repository and create a branch from `main`.
2. Build the debug APK (`gradle assembleDebug`) and run the Python tests:
   ```bash
   python -m unittest discover -s tests -v
   ```
3. Keep PRs focused on one fix or feature, and do not commit `local.properties`, keystores, or build outputs.
