# LGPL-2.1+ FFmpeg Dynamic Relinking & Source Offer (`ADR-005`)

Chaos VR loads FFmpeg decoder libraries strictly as **dynamically linked shared objects** (`libavcodec.so`, `libavformat.so`, `libavutil.so`, `libswresample.so`) built with:

```text
--disable-gpl --disable-nonfree --enable-shared --disable-static
```

Zero GPL or nonfree codecs (`libx264`, `libx265`, `libfdk-aac`, `libxvid`) are enabled or linked.

## End-User Library Replacement (LGPL-2.1 Section 6)

1. Obtain the matching FFmpeg source tarball (offered for at least 3 years alongside every binary release).
2. Rebuild arm64-v8a shared libraries using `scripts/build/build_lgpl_ffmpeg.sh <ffmpeg-src> <out-dir>`.
3. Verify zero GPL/nonfree symbols using `python3 scripts/ci/check_lgpl_ffmpeg_audit.py --so-dir <out-dir>/lib`.
4. Replace `lib/arm64-v8a/lib{avcodec,avformat,avutil,swresample}.so` inside an unpacked copy of `chaos-vr-v1.0.0.apk`, run `zipalign -p -f 4`, and re-sign with your own key.
