# Third-party notices

The app shows the license texts of all bundled third-party code under
**Settings > Open-source licenses**. The build collects them from the Rust crates
in `native/Cargo.lock`, the libraries on the runtime classpath and the texts in
`app/licenses/`, and fails on a dependency whose license it does not know.

Crates offered under Apache-2.0 among other licenses are used under Apache-2.0.
The [Symphonia](https://github.com/pdeljanov/Symphonia) crates are under MPL-2.0
and used unmodified; their source is at that address and on
[crates.io](https://crates.io/crates/symphonia).

The C and C++ code listed below is included as Git submodules under
`native/third_party/` and compiled into `libmirelia_android.so`.

## r8brain-free-src 7.7

- Author: Aleksey Vaneev
- License: MIT
- Source: https://github.com/avaneev/r8brain-free-src
- License text: [LICENSE](https://github.com/avaneev/r8brain-free-src/blob/9ca64dacf35ef633d7648cfaa8e82fd0ca8e41d6/LICENSE)
  (`native/third_party/r8brain-free-src/LICENSE` in a checkout)

## Ooura FFT

- Author: Takuya OOURA
- Source: http://www.kurims.kyoto-u.ac.jp/~ooura/fft.html
- Used through the wrapper `native/third_party/r8brain-free-src/fft/fft4g.h`
  of r8brain-free-src, whose header gives this notice:

  > Functions from the FFT package by: Copyright(C) 1996-2001 Takuya OOURA
  > http://www.kurims.kyoto-u.ac.jp/~ooura/fft.html
  >
  > Modified and used with permission granted by the license. Modifications
  > include a one-time `ip` and `w` arrays initialization for the rdft()
  > function, which are then passed to it as `const` arrays.
  >
  > Here, the original "fft4g.c" file was wrapped into the "ooura_fft" class.
