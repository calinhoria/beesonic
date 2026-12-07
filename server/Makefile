.PHONY: css build run test
css:
	cd web && npx @tailwindcss/cli -i src/input.css -o static/app.css --minify
build: css
	CGO_ENABLED=0 go build -trimpath -ldflags "-s -w" -o beesonic .
run: build
	./beesonic -music ./music -data ./data
test:
	go vet ./... && go test ./...
