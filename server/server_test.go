package main

import (
	"bytes"
	"encoding/json"
	"io"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

var pngBytes = append([]byte{0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}, []byte("fake-png-body-1234567890")...)
var jpegBytes = append([]byte{0xFF, 0xD8, 0xFF, 0xE0}, []byte("fake-jpeg-body-1234567890")...)

func newTestServer(t *testing.T, mutate func(*Config)) (*httptest.Server, Config) {
	t.Helper()
	cfg := Config{
		DataDir:     filepath.Join(t.TempDir(), "data"),
		MaxUploadMB: 4,
	}
	if mutate != nil {
		mutate(&cfg)
	}
	srv, err := NewServer(cfg)
	if err != nil {
		t.Fatalf("NewServer: %v", err)
	}
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	return ts, cfg
}

func doUpload(t *testing.T, base string, body []byte, headers map[string]string) (*http.Response, uploadResponse) {
	t.Helper()
	req, err := http.NewRequest(http.MethodPost, base+"/api/upload", bytes.NewReader(body))
	if err != nil {
		t.Fatalf("new request: %v", err)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	if req.Header.Get("Content-Type") == "" {
		req.Header.Set("Content-Type", "application/octet-stream")
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("upload request: %v", err)
	}
	defer resp.Body.Close()
	var parsed uploadResponse
	if strings.HasPrefix(resp.Header.Get("Content-Type"), "application/json") {
		_ = json.NewDecoder(resp.Body).Decode(&parsed)
	}
	return resp, parsed
}

func TestUploadAndPreviewRaw(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	resp, up := doUpload(t, ts.URL, pngBytes, map[string]string{
		"Content-Type":     "image/png",
		"X-WeTrace-Kind":   "image",
		"X-WeTrace-Name":   "photo.png",
		"X-WeTrace-Token":  "ignored-when-no-token",
		"X-WeTrace-Header": "x",
	})
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d", resp.StatusCode)
	}
	if !up.Created || up.Mime != "image/png" || up.Size != int64(len(pngBytes)) || up.Kind != "image" {
		t.Fatalf("unexpected upload response: %+v", up)
	}
	if len(up.ID) != 64 || up.URL != ts.URL+"/files/"+up.ID+".png" || up.PreviewURL != ts.URL+"/preview/"+up.ID+".png" {
		t.Fatalf("unexpected urls: %+v", up)
	}

	// 通过返回的远程地址读取（模拟 HTML / SVG 中的远程渲染）
	fileResp, err := http.Get(up.URL)
	if err != nil {
		t.Fatalf("get file: %v", err)
	}
	body, _ := io.ReadAll(fileResp.Body)
	fileResp.Body.Close()
	if fileResp.StatusCode != http.StatusOK || !bytes.Equal(body, pngBytes) {
		t.Fatalf("file fetch mismatch: status=%d len=%d", fileResp.StatusCode, len(body))
	}
	if got := fileResp.Header.Get("Content-Type"); got != "image/png" {
		t.Fatalf("content-type = %q", got)
	}
	if got := fileResp.Header.Get("Cache-Control"); !strings.Contains(got, "immutable") {
		t.Fatalf("cache-control = %q", got)
	}
	if got := fileResp.Header.Get("ETag"); got != `"`+up.ID+`"` {
		t.Fatalf("etag = %q", got)
	}
	if got := fileResp.Header.Get("Content-Disposition"); !strings.HasPrefix(got, "inline") {
		t.Fatalf("content-disposition = %q", got)
	}

	// 预览接口
	previewResp, err := http.Get(up.PreviewURL)
	if err != nil {
		t.Fatalf("get preview: %v", err)
	}
	previewBody, _ := io.ReadAll(previewResp.Body)
	previewResp.Body.Close()
	if previewResp.StatusCode != http.StatusOK || !bytes.Equal(previewBody, pngBytes) {
		t.Fatalf("preview mismatch: status=%d", previewResp.StatusCode)
	}

	// Range 请求（浏览器 / 播放器拖动进度）
	rangeReq, _ := http.NewRequest(http.MethodGet, up.URL, nil)
	rangeReq.Header.Set("Range", "bytes=0-3")
	rangeResp, err := http.DefaultClient.Do(rangeReq)
	if err != nil {
		t.Fatalf("range request: %v", err)
	}
	rangeBody, _ := io.ReadAll(rangeResp.Body)
	rangeResp.Body.Close()
	if rangeResp.StatusCode != http.StatusPartialContent || !bytes.Equal(rangeBody, pngBytes[:4]) {
		t.Fatalf("range status=%d body=%x", rangeResp.StatusCode, rangeBody)
	}

	// 下载模式
	dlResp, err := http.Get(up.URL + "?download=1")
	if err != nil {
		t.Fatalf("download: %v", err)
	}
	dlResp.Body.Close()
	if got := dlResp.Header.Get("Content-Disposition"); !strings.HasPrefix(got, "attachment") {
		t.Fatalf("download disposition = %q", got)
	}
}

func TestUploadDeduplicatesByContent(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	_, first := doUpload(t, ts.URL, pngBytes, map[string]string{"Content-Type": "image/png", "X-WeTrace-Name": "a.png"})
	_, second := doUpload(t, ts.URL, pngBytes, map[string]string{"Content-Type": "image/png", "X-WeTrace-Name": "b.png"})
	if !first.Created {
		t.Fatalf("first upload should be created")
	}
	if second.Created || second.ID != first.ID || second.URL != first.URL {
		t.Fatalf("second upload should reuse existing: %+v vs %+v", second, first)
	}
	health := getHealth(t, ts.URL)
	if health.Files != 1 {
		t.Fatalf("files = %d, want 1", health.Files)
	}
	// 不同内容生成不同 ID
	_, other := doUpload(t, ts.URL, jpegBytes, map[string]string{"Content-Type": "image/jpeg"})
	if other.ID == first.ID || !other.Created || other.Mime != "image/jpeg" {
		t.Fatalf("unexpected second content response: %+v", other)
	}
}

func TestUploadMultipart(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	var buf bytes.Buffer
	writer := multipart.NewWriter(&buf)
	part, err := writer.CreateFormFile("file", "封面.jpg")
	if err != nil {
		t.Fatal(err)
	}
	_, _ = part.Write(jpegBytes)
	_ = writer.WriteField("kind", "video")
	_ = writer.WriteField("name", "视频封面.jpg")
	_ = writer.Close()

	req, _ := http.NewRequest(http.MethodPost, ts.URL+"/api/upload", &buf)
	req.Header.Set("Content-Type", writer.FormDataContentType())
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var up uploadResponse
	_ = json.NewDecoder(resp.Body).Decode(&up)
	if resp.StatusCode != http.StatusOK || up.Mime != "image/jpeg" || up.Kind != "video" {
		t.Fatalf("status=%d up=%+v", resp.StatusCode, up)
	}
	if up.Name != "视频封面.jpg" {
		t.Fatalf("name = %q", up.Name)
	}
}

func TestUploadRejectsNonBinaryContent(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	cases := []struct {
		name        string
		body        []byte
		contentType string
	}{
		{"plain text", []byte("hello, this is a chat message"), "text/plain"},
		{"json", []byte(`{"text":"hello"}`), "application/json"},
		{"html", []byte("<html><body>hi</body></html>"), "text/html"},
		{"svg", []byte(`<svg xmlns="http://www.w3.org/2000/svg"></svg>`), "image/svg+xml"},
		{"xml", []byte(`<?xml version="1.0"?><msg><appmsg/></msg>`), "application/xml"},
	}
	for _, tc := range cases {
		resp, _ := doUpload(t, ts.URL, tc.body, map[string]string{"Content-Type": tc.contentType})
		resp.Body.Close()
		if resp.StatusCode != http.StatusUnsupportedMediaType {
			t.Fatalf("%s: status = %d, want 415", tc.name, resp.StatusCode)
		}
	}
	resp, _ := doUpload(t, ts.URL, nil, map[string]string{"Content-Type": "image/png"})
	resp.Body.Close()
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("empty upload status = %d, want 400", resp.StatusCode)
	}
}

func TestUploadAuth(t *testing.T) {
	ts, _ := newTestServer(t, func(cfg *Config) { cfg.Token = "s3cret" })
	resp, _ := doUpload(t, ts.URL, pngBytes, map[string]string{"Content-Type": "image/png"})
	resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("missing token status = %d", resp.StatusCode)
	}
	resp, _ = doUpload(t, ts.URL, pngBytes, map[string]string{"Content-Type": "image/png", "X-WeTrace-Token": "wrong"})
	resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("wrong token status = %d", resp.StatusCode)
	}
	resp, up := doUpload(t, ts.URL, pngBytes, map[string]string{"Content-Type": "image/png", "X-WeTrace-Token": "s3cret"})
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || up.ID == "" {
		t.Fatalf("header token status = %d", resp.StatusCode)
	}
	// 读取接口无需令牌，浏览器 <img src> 可直接访问
	fileResp, err := http.Get(up.URL)
	if err != nil {
		t.Fatal(err)
	}
	fileResp.Body.Close()
	if fileResp.StatusCode != http.StatusOK {
		t.Fatalf("public file status = %d", fileResp.StatusCode)
	}
	resp, _ = doUpload(t, ts.URL, jpegBytes, map[string]string{"Content-Type": "image/jpeg", "Authorization": "Bearer s3cret"})
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("bearer token status = %d", resp.StatusCode)
	}
}

func TestUploadSizeLimit(t *testing.T) {
	ts, _ := newTestServer(t, func(cfg *Config) { cfg.MaxUploadMB = 1 })
	large := append([]byte{0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}, bytes.Repeat([]byte{1}, 1<<20)...)
	resp, _ := doUpload(t, ts.URL, large, map[string]string{"Content-Type": "image/png"})
	resp.Body.Close()
	if resp.StatusCode != http.StatusRequestEntityTooLarge {
		t.Fatalf("status = %d, want 413", resp.StatusCode)
	}
}

func TestUploadStreamsLargerThanMemoryBuffer(t *testing.T) {
	ts, _ := newTestServer(t, func(cfg *Config) { cfg.MaxUploadMB = 8 })
	// 3 MB 视频（超过旧的 1MB multipart 内存阈值），验证流式写盘与 Range 读取都正常。
	video := append([]byte("\x00\x00\x00\x18ftypmp42"), bytes.Repeat([]byte{0x2A}, 3<<20)...)
	resp, up := doUpload(t, ts.URL, video, map[string]string{
		"Content-Type":   "video/mp4",
		"X-WeTrace-Kind": "video-file",
		"X-WeTrace-Name": "big.mp4",
	})
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || up.Mime != "video/mp4" || up.Size != int64(len(video)) || up.Kind != "video-file" {
		t.Fatalf("status=%d up=%+v", resp.StatusCode, up)
	}
	req, _ := http.NewRequest(http.MethodGet, up.URL, nil)
	req.Header.Set("Range", "bytes=0-3")
	rangeResp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(rangeResp.Body)
	rangeResp.Body.Close()
	if rangeResp.StatusCode != http.StatusPartialContent || !bytes.Equal(body, video[:4]) {
		t.Fatalf("range status=%d len=%d", rangeResp.StatusCode, len(body))
	}
}

func TestUploadPreservesFileExtensionAndOfficeMime(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	// 未知二进制 + octet-stream：按文件名保留 .docx 扩展名，便于浏览器下载后直接打开。
	blob := []byte{0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08}
	resp, up := doUpload(t, ts.URL, blob, map[string]string{
		"Content-Type":   "application/octet-stream",
		"X-WeTrace-Kind": "file",
		"X-WeTrace-Name": "合同.docx",
	})
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || up.Name != "合同.docx" || up.URL[len(up.URL)-5:] != ".docx" {
		t.Fatalf("status=%d up=%+v", resp.StatusCode, up)
	}
	// ZIP 魔数但声明为 docx：保留 Office MIME 与扩展名。
	docx := append([]byte("PK\x03\x04"), bytes.Repeat([]byte{0x11}, 64)...)
	resp, up = doUpload(t, ts.URL, docx, map[string]string{
		"Content-Type":   "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
		"X-WeTrace-Kind": "file",
		"X-WeTrace-Name": "报告.docx",
	})
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || up.Mime != "application/vnd.openxmlformats-officedocument.wordprocessingml.document" || up.URL[len(up.URL)-5:] != ".docx" {
		t.Fatalf("status=%d up=%+v", resp.StatusCode, up)
	}
	// 普通 ZIP 仍按 zip 处理。
	zipBytes := append([]byte("PK\x03\x04"), bytes.Repeat([]byte{0x22}, 64)...)
	resp, up = doUpload(t, ts.URL, zipBytes, map[string]string{"Content-Type": "application/zip", "X-WeTrace-Name": "a.zip"})
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || up.Mime != "application/zip" || up.URL[len(up.URL)-4:] != ".zip" {
		t.Fatalf("status=%d up=%+v", resp.StatusCode, up)
	}
}

func TestDefaultMaxUploadIsOneGigabyte(t *testing.T) {
	t.Setenv("WETRACE_MAX_MB", "")
	if got := maxUploadFromEnv(); got != 1024 {
		t.Fatalf("default MaxUploadMB = %d, want 1024", got)
	}
	t.Setenv("WETRACE_MAX_MB", "not-a-number")
	if got := maxUploadFromEnv(); got != 1024 {
		t.Fatalf("invalid MaxUploadMB fallback = %d, want 1024", got)
	}
	t.Setenv("WETRACE_MAX_MB", "64")
	if got := maxUploadFromEnv(); got != 64 {
		t.Fatalf("configured MaxUploadMB = %d, want 64", got)
	}
}

func TestPreviewValidationAndMissing(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	for _, path := range []string{
		"/preview/not-a-hash.png",
		"/preview/" + strings.Repeat("a", 64) + ".png",
		"/files/" + strings.Repeat("z", 64),
		"/preview/..%2F..%2Fetc%2Fpasswd",
	} {
		resp, err := http.Get(ts.URL + path)
		if err != nil {
			t.Fatalf("get %s: %v", path, err)
		}
		resp.Body.Close()
		if resp.StatusCode == http.StatusOK {
			t.Fatalf("%s unexpectedly returned 200", path)
		}
	}
	metaResp, err := http.Get(ts.URL + "/api/files/" + strings.Repeat("a", 64))
	if err != nil {
		t.Fatal(err)
	}
	metaResp.Body.Close()
	if metaResp.StatusCode != http.StatusNotFound {
		t.Fatalf("missing meta status = %d", metaResp.StatusCode)
	}
}

func TestPersistenceAcrossRestart(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "data")
	cfg := Config{DataDir: dir, MaxUploadMB: 4}
	first, err := NewServer(cfg)
	if err != nil {
		t.Fatal(err)
	}
	ts := httptest.NewServer(first.Handler())
	_, up := doUpload(t, ts.URL, pngBytes, map[string]string{"Content-Type": "image/png", "X-WeTrace-Name": "persist.png"})
	ts.Close()

	second, err := NewServer(cfg)
	if err != nil {
		t.Fatal(err)
	}
	if second.store.Count() != 1 {
		t.Fatalf("count after reopen = %d", second.store.Count())
	}
	rec, ok := second.store.Get(up.ID)
	if !ok || rec.Name != "persist.png" {
		t.Fatalf("record not persisted: %+v ok=%v", rec, ok)
	}
	if _, err := os.Stat(second.store.Path(rec)); err != nil {
		t.Fatalf("file missing after reopen: %v", err)
	}
	ts2 := httptest.NewServer(second.Handler())
	defer ts2.Close()
	_, again := doUpload(t, ts2.URL, pngBytes, map[string]string{"Content-Type": "image/png"})
	if again.Created || again.ID != up.ID {
		t.Fatalf("expected dedupe after restart: %+v", again)
	}
}

func TestPublicBaseAndForwardedProto(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	req, _ := http.NewRequest(http.MethodPost, ts.URL+"/api/upload", bytes.NewReader(pngBytes))
	req.Header.Set("Content-Type", "image/png")
	req.Host = "media.example.com"
	req.Header.Set("X-Forwarded-Proto", "https")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var up uploadResponse
	_ = json.NewDecoder(resp.Body).Decode(&up)
	if !strings.HasPrefix(up.URL, "https://media.example.com/files/") {
		t.Fatalf("url = %q", up.URL)
	}

	ts2, _ := newTestServer(t, func(cfg *Config) { cfg.PublicBase = "https://cdn.example.com/wetrace" })
	_, up2 := doUpload(t, ts2.URL, pngBytes, map[string]string{"Content-Type": "image/png"})
	if up2.URL != "https://cdn.example.com/wetrace/files/"+up2.ID+".png" {
		t.Fatalf("public base url = %q", up2.URL)
	}
}

func TestHealthAndIndexPage(t *testing.T) {
	ts, _ := newTestServer(t, nil)
	_, up := doUpload(t, ts.URL, pngBytes, map[string]string{"Content-Type": "image/png", "X-WeTrace-Name": "预览图.png"})
	health := getHealth(t, ts.URL)
	if health.Status != "ok" || health.Files != 1 {
		t.Fatalf("health = %+v", health)
	}
	resp, err := http.Get(ts.URL + "/")
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	page := string(body)
	if resp.StatusCode != http.StatusOK || !strings.Contains(page, "微迹媒体服务器") || !strings.Contains(page, "预览图.png") || !strings.Contains(page, "/preview/"+up.ID+".png") {
		t.Fatalf("index page unexpected: status=%d", resp.StatusCode)
	}
}

func TestDetectBinary(t *testing.T) {
	cases := []struct {
		name     string
		data     []byte
		claimed  string
		wantMime string
		wantExt  string
		wantErr  bool
	}{
		{"png", pngBytes, "", "image/png", ".png", false},
		{"jpeg", jpegBytes, "", "image/jpeg", ".jpg", false},
		{"gif", []byte("GIF89a....."), "", "image/gif", ".gif", false},
		{"webp", append(append([]byte("RIFF\x00\x00\x00\x00"), []byte("WEBP")...), []byte("....")...), "", "image/webp", ".webp", false},
		{"amr", []byte("#!AMR\n123456"), "", "audio/amr", ".amr", false},
		{"silk", []byte("#!SILK_V3\x00\x00"), "", "audio/silk", ".silk", false},
		{"silk-prefixed", append([]byte{0x02}, []byte("#!SILK_V3\x00")...), "", "audio/silk", ".silk", false},
		{"mp3", []byte("ID3\x04\x00\x00"), "", "audio/mpeg", ".mp3", false},
		{"wav", append(append([]byte("RIFF\x00\x00\x00\x00"), []byte("WAVE")...), []byte("fmt ")...), "", "audio/wav", ".wav", false},
		{"mp4", append([]byte("\x00\x00\x00\x18ftypmp42"), []byte("....")...), "", "video/mp4", ".mp4", false},
		{"m4a", append([]byte("\x00\x00\x00\x18ftypM4A "), []byte("....")...), "", "audio/mp4", ".m4a", false},
		{"webm", []byte{0x1A, 0x45, 0xDF, 0xA3, 0x01}, "", "video/webm", ".webm", false},
		{"pdf", []byte("%PDF-1.7"), "", "application/pdf", ".pdf", false},
		{"zip", []byte("PK\x03\x04....."), "", "application/zip", ".zip", false},
		{"fallback image", []byte{0x01, 0x02, 0x03}, "image/x-icon", "image/x-icon", ".bin", false},
		{"fallback octet", []byte{0x01, 0x02, 0x03}, "application/octet-stream", "application/octet-stream", ".bin", false},
		{"reject text", []byte("plain text"), "text/plain", "", "", true},
		{"reject json", []byte(`{"a":1}`), "application/json", "", "", true},
		{"reject svg", []byte("<svg></svg>"), "image/svg+xml", "", "", true},
		{"reject empty", nil, "image/png", "", "", true},
	}
	for _, tc := range cases {
		mime, ext, err := detectBinary(tc.data, tc.claimed)
		if tc.wantErr {
			if err == nil {
				t.Fatalf("%s: expected error, got %q %q", tc.name, mime, ext)
			}
			continue
		}
		if err != nil || mime != tc.wantMime || ext != tc.wantExt {
			t.Fatalf("%s: got (%q, %q, %v), want (%q, %q)", tc.name, mime, ext, err, tc.wantMime, tc.wantExt)
		}
	}
}

type healthResponse struct {
	Status string `json:"status"`
	Files  int    `json:"files"`
}

func getHealth(t *testing.T, base string) healthResponse {
	t.Helper()
	resp, err := http.Get(base + "/api/health")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var parsed healthResponse
	if err := json.NewDecoder(resp.Body).Decode(&parsed); err != nil {
		t.Fatal(err)
	}
	return parsed
}
