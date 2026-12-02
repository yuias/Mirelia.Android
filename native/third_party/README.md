# Third-party sources

Each directory here is a Git submodule pinned to an upstream commit. The build
uses the upstream files unmodified. See `THIRD-PARTY-NOTICES.md` in the
repository root for the license notices.

To move to a newer upstream commit, check it out inside the submodule, build and
run the tests, then commit the new submodule pointer and update the commit and
version below.

## r8brain-free-src

- URL: https://github.com/avaneev/r8brain-free-src
- Commit: `9ca64dacf35ef633d7648cfaa8e82fd0ca8e41d6`
- Version: 7.7 (`R8B_VERSION` in `r8bbase.h`)
- License: MIT, see `r8brain-free-src/LICENSE`
- Used: `CDSPResampler.h` and the headers it includes. No `.cpp` file is needed
  to link.
- FFT: the build uses the Ooura FFT in `fft/fft4g.h` (no PFFFT, no IPP).
