FROM mwader/static-ffmpeg:7.1.1@sha256:11a44711684c0b9f754c047dcd64235b8b52deab251bd0e0a86f22faa160749c AS media
FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0
COPY --from=media /ffmpeg /ffprobe /usr/bin/
COPY p0 /usr/local/bin/p0
USER 65532:65532
ENTRYPOINT ["p0"]
CMD ["-sample","-jobs","1","-source","/source","-data","/data"]
