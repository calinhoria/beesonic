FROM golang:1.26-alpine AS build
WORKDIR /src
COPY . .
RUN CGO_ENABLED=0 go build -trimpath -ldflags "-s -w" -o /beesonic .

FROM alpine:3.20
RUN apk add --no-cache ffmpeg ca-certificates   # ffmpeg is optional: enables transcoding
COPY --from=build /beesonic /usr/local/bin/beesonic
ENV BEESONIC_MUSIC=/music BEESONIC_DATA=/data
VOLUME ["/music", "/data"]
EXPOSE 4533
ENTRYPOINT ["beesonic"]
