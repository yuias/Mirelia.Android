# Third-party sources

Code in this directory is vendored from upstream and must stay byte-for-byte
unmodified. `.gitattributes` marks `native/third_party/**` as `-text`, so line
endings are not rewritten. See `THIRD-PARTY-NOTICES.md` in the repository root
for the license notices.

## r8brain-free-src

- URL: https://github.com/avaneev/r8brain-free-src
- Commit: `9ca64dacf35ef633d7648cfaa8e82fd0ca8e41d6`
- Version: 7.7 (`R8B_VERSION` in `r8bbase.h`)
- License: MIT, see `r8brain-free-src/LICENSE`
- Status: unmodified subset. It holds `LICENSE` and the files that
  `CDSPResampler.h` includes transitively, at their upstream relative paths. No
  `.cpp` file is needed to link.
- FFT: the build uses the Ooura FFT in `fft/fft4g.h` (no PFFFT, no IPP).

Files, sorted:

```
CDSPBlockConvolver.h
CDSPFIRFilter.h
CDSPFracInterpolator.h
CDSPHBDownsampler.h
CDSPHBDownsampler.inc
CDSPHBUpsampler.h
CDSPHBUpsampler.inc
CDSPProcessor.h
CDSPRealFFT.h
CDSPResampler.h
CDSPSincFilterGen.h
LICENSE
fft/fft4g.h
r8bbase.h
r8bconf.h
```
