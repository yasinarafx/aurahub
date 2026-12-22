# AuraHub

Personal test project. Not for public distribution yet.

## Program 1 - build test

Push to `main` (or run the workflow manually from the Actions tab).
GitHub Actions builds every extension module into a `.cs3` file and
generates `plugins.json`. Download the `cloudstream-build` artifact
from the finished Actions run, then install the `.cs3` file in the
CloudStream app on the phone to test.

## Structure

- `ExampleProvider/` - sample extension used to verify the build system
- `.github/workflows/build.yml` - cloud build (JDK 17 + Android SDK)
- `repo.json` - repository manifest template for later public release;
  replace `USERNAME/REPO` before publishing

Based on the official CloudStream plugin template
(recloudstream/TestPlugins, public domain).
