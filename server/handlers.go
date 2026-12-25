package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strings"
	"time"
)

var (
	idPattern    = regexp.MustCompile(`^[a-f0-9]{64}$`)
	kindPattern  = regexp.MustCompile(`^[a-z0-9_-]{1,32}$`)
	unsafeName   = regexp.MustCompile(`[\\/:*?"<>|\p{Cntrl}]`)
	extPattern   = regexp.MustCompile(`^\.[a-z0-9]{1,8}$`)
	validKinds   = map[string]bool{"avatar": true, "image": true, "video": true, "sticker": true, "emoji": true, "voice": true, "video-file": true, "file": true, "app": true}
	errTooLarge  = errors.New("payload too large")
	jsonTypeName = "application/json; charset=utf-8"
)

// Server 提供上传与预览两类接口。
type Server struct {
	cfg   Config
	store *Store
}

// NewServer 初始化存储并返回 HTTP 服务。
func NewServer(cfg Config) (*Server, error) {
	store, err := OpenStore(cfg.DataDir)
	if err != nil {
		return nil, err
	}
	return &Server{cfg: cfg, store: store}, nil
}

// Handler 返回带日志与 CORS 的路由处理器。
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /api/upload", s.handleUpload)
	mux.HandleFunc("GET /api/health", s.handleHealth)
	mux.HandleFunc("GET /healthz", s.handleHealth)
	mux.HandleFunc("GET /api/files/{id}", s.handleMeta)
	mux.HandleFunc("GET /preview/{id}", s.handleInline)
	mux.HandleFunc("HEAD /preview/{id}", s.handleInline)
	mux.HandleFunc("GET /files/{id}", s.handleInline)
	mux.HandleFunc("HEAD /files/{id}", s.handleInline)
	mux.HandleFunc("GET /{$}", s.handleIndex)
	return withLogging(withCORS(mux))
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"status":    "ok",
		"service":   "wetrace-media",
		"version":   version,
		"files":     s.store.Count(),
		"maxUpload": s.cfg.MaxUploadMB,
		"time":      time.Now().UnixMilli(),
	})
}

type uploadResponse struct {
	ID         string `json:"id"`
	URL        string `json:"url"`
	PreviewURL string `json:"previewUrl"`
	SHA256     string `json:"sha256"`
	Size       int64  `json:"size"`
	Mime       string `json:"mime"`
	Name       string `json:"name"`
	Kind       string `json:"kind"`
	Created    bool   `json:"created"`
}

func (s *Server) handleUpload(w http.ResponseWriter, r *http.Request) {
	if !s.authorized(r) {
		writeError(w, http.StatusUnauthorized, "上传令牌无效或缺失")
		return
	}
	limit := s.cfg.MaxUploadMB << 20
	// multipart 表单会额外包含少量字段与边界开销，预留 8 MB 余量；文件本体仍严格限制在 limit 以内。
	r.Body = http.MaxBytesReader(w, r.Body, limit+(8<<20))

	kind := sanitizeKind(r.Header.Get("X-WeTrace-Kind"))
	name := decodeHeaderName(r.Header.Get("X-WeTrace-Name"))
	claimed := r.Header.Get("Content-Type")
	var (
		tmpPath string
		size    int64
		sha     string
		head    []byte
	)
	defer func() {
		if tmpPath != "" {
			_ = os.Remove(tmpPath)
		}
	}()
	tooLargeMsg := fmt.Sprintf("文件超过 %d MB 上限", s.cfg.MaxUploadMB)

	if strings.HasPrefix(strings.ToLower(strings.TrimSpace(claimed)), "multipart/form-data") {
		reader, err := r.MultipartReader()
		if err != nil {
			writeError(w, http.StatusBadRequest, "无法解析上传表单")
			return
		}
		gotFile := false
		for {
			part, partErr := reader.NextPart()
			if errors.Is(partErr, io.EOF) {
				break
			}
			if partErr != nil {
				var maxErr *http.MaxBytesError
				if errors.As(partErr, &maxErr) {
					writeError(w, http.StatusRequestEntityTooLarge, tooLargeMsg)
					return
				}
				writeError(w, http.StatusBadRequest, "无法解析上传表单")
				return
			}
			field := part.FormName()
			if field == "file" && !gotFile {
				gotFile = true
				if name == "" {
					name = strings.TrimSpace(part.FileName())
				}
				path, copied, digest, headBytes, streamErr := s.streamToTemp(part, limit)
				_ = part.Close()
				if streamErr != nil {
					if errors.Is(streamErr, errTooLarge) {
						writeError(w, http.StatusRequestEntityTooLarge, tooLargeMsg)
						return
					}
					var maxErr *http.MaxBytesError
					if errors.As(streamErr, &maxErr) {
						writeError(w, http.StatusRequestEntityTooLarge, tooLargeMsg)
						return
					}
					writeError(w, http.StatusBadRequest, "读取上传内容失败")
					return
				}
				tmpPath, size, sha, head = path, copied, digest, headBytes
				continue
			}
			value, _ := io.ReadAll(io.LimitReader(part, 4096))
			_ = part.Close()
			switch field {
			case "kind":
				if kind == "" {
					kind = sanitizeKind(string(value))
				}
			case "name":
				if trimmed := strings.TrimSpace(string(value)); trimmed != "" {
					name = trimmed
				}
			}
		}
		if !gotFile || tmpPath == "" {
			writeError(w, http.StatusBadRequest, "缺少 file 字段")
			return
		}
	} else {
		path, copied, digest, headBytes, err := s.streamToTemp(r.Body, limit)
		if err != nil {
			if errors.Is(err, errTooLarge) {
				writeError(w, http.StatusRequestEntityTooLarge, tooLargeMsg)
				return
			}
			var maxErr *http.MaxBytesError
			if errors.As(err, &maxErr) {
				writeError(w, http.StatusRequestEntityTooLarge, tooLargeMsg)
				return
			}
			writeError(w, http.StatusBadRequest, "读取上传内容失败")
			return
		}
		tmpPath, size, sha, head = path, copied, digest, headBytes
	}
	if size == 0 {
		writeError(w, http.StatusBadRequest, "上传内容为空")
		return
	}

	mime, ext, detectErr := detectBinary(head, claimed)
	if detectErr != nil {
		writeError(w, http.StatusUnsupportedMediaType, "仅支持上传图片、音频、视频、文件等二进制资源，不接收文本内容")
		return
	}
	if kind == "" {
		kind = kindForMime(mime)
	}
	if ext == ".bin" {
		if fromName := extensionFromName(name); fromName != "" {
			ext = fromName
		}
	}
	name = sanitizeName(name, kind, ext)
	rec, created, saveErr := s.store.SaveFromTemp(tmpPath, sha, size, SaveMeta{Ext: ext, Mime: mime, Name: name, Kind: kind})
	if saveErr != nil {
		log.Printf("save upload failed: %v", saveErr)
		writeError(w, http.StatusInternalServerError, "保存文件失败")
		return
	}
	tmpPath = "" // 已移入最终存储或被去重丢弃，无需再清理
	base := s.publicBase(r)
	writeJSON(w, http.StatusOK, uploadResponse{
		ID:         rec.ID,
		URL:        base + "/files/" + rec.ID + rec.Ext,
		PreviewURL: base + "/preview/" + rec.ID + rec.Ext,
		SHA256:     rec.ID,
		Size:       rec.Size,
		Mime:       rec.Mime,
		Name:       rec.Name,
		Kind:       rec.Kind,
		Created:    created,
	})
}

// headBuffer 只保留流的前 max 字节，用于魔数识别，避免把大文件整体读入内存。
type headBuffer struct {
	buf []byte
	max int
}

func (h *headBuffer) Write(p []byte) (int, error) {
	if len(h.buf) < h.max {
		remain := h.max - len(h.buf)
		if remain > len(p) {
			remain = len(p)
		}
		h.buf = append(h.buf, p[:remain]...)
	}
	return len(p), nil
}

// streamToTemp 把请求体流式写入数据目录下的临时文件，同时计算 SHA-256 并保留文件头用于魔数识别。
func (s *Server) streamToTemp(reader io.Reader, limit int64) (path string, size int64, sha string, head []byte, err error) {
	file, err := s.store.TempFile()
	if err != nil {
		return "", 0, "", nil, err
	}
	name := file.Name()
	success := false
	defer func() {
		if !success {
			_ = file.Close()
			_ = os.Remove(name)
		}
	}()
	hasher := sha256.New()
	headCapture := &headBuffer{max: 64}
	copied, copyErr := io.CopyBuffer(
		io.MultiWriter(file, hasher, headCapture),
		io.LimitReader(reader, limit+1),
		make([]byte, 256*1024),
	)
	if copyErr != nil {
		return "", 0, "", nil, copyErr
	}
	if copied > limit {
		return "", 0, "", nil, errTooLarge
	}
	if closeErr := file.Close(); closeErr != nil {
		return "", 0, "", nil, closeErr
	}
	success = true
	return name, copied, hex.EncodeToString(hasher.Sum(nil)), headCapture.buf, nil
}

// extensionFromName 从文件名中提取安全的扩展名（如 .docx / .pdf），用于 octet-stream 上传时保留原始类型。
func extensionFromName(name string) string {
	value := strings.ToLower(strings.TrimSpace(name))
	if idx := strings.LastIndexAny(value, `/\`); idx >= 0 {
		value = value[idx+1:]
	}
	idx := strings.LastIndexByte(value, '.')
	if idx < 0 || idx == len(value)-1 {
		return ""
	}
	ext := value[idx:]
	if !extPattern.MatchString(ext) {
		return ""
	}
	return ext
}

func (s *Server) handleMeta(w http.ResponseWriter, r *http.Request) {
	id, ok := parseID(r.PathValue("id"))
	if !ok {
		writeError(w, http.StatusBadRequest, "无效的文件 ID")
		return
	}
	rec, ok := s.store.Get(id)
	if !ok {
		writeError(w, http.StatusNotFound, "文件不存在")
		return
	}
	base := s.publicBase(r)
	writeJSON(w, http.StatusOK, map[string]any{
		"id":         rec.ID,
		"url":        base + "/files/" + rec.ID + rec.Ext,
		"previewUrl": base + "/preview/" + rec.ID + rec.Ext,
		"size":       rec.Size,
		"mime":       rec.Mime,
		"name":       rec.Name,
		"kind":       rec.Kind,
		"createdAt":  rec.CreatedAt,
	})
}

// handleInline 提供远程预览/访问：图片、音频、视频均以 inline 方式返回，支持 Range 与强缓存。
func (s *Server) handleInline(w http.ResponseWriter, r *http.Request) {
	id, ok := parseID(r.PathValue("id"))
	if !ok {
		writeError(w, http.StatusBadRequest, "无效的文件 ID")
		return
	}
	rec, ok := s.store.Get(id)
	if !ok {
		writeError(w, http.StatusNotFound, "文件不存在")
		return
	}
	file, err := os.Open(s.store.Path(rec))
	if err != nil {
		writeError(w, http.StatusNotFound, "文件不存在")
		return
	}
	defer file.Close()

	disposition := "inline"
	if r.URL.Query().Get("download") == "1" {
		disposition = "attachment"
	}
	filename := rec.Name
	if filename == "" {
		filename = rec.ID + rec.Ext
	}
	w.Header().Set("Content-Type", rec.Mime)
	w.Header().Set("Content-Disposition", fmt.Sprintf("%s; filename*=UTF-8''%s", disposition, url.PathEscape(filename)))
	w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	w.Header().Set("ETag", `"`+rec.ID+`"`)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Accept-Ranges", "bytes")
	http.ServeContent(w, r, filename, time.UnixMilli(rec.CreatedAt), file)
}

// handleIndex 提供一个简单的浏览页面，方便在浏览器中检查已上传的媒体。
func (s *Server) handleIndex(w http.ResponseWriter, r *http.Request) {
	records := s.store.List()
	var b strings.Builder
	b.WriteString(`<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">`)
	b.WriteString(`<meta name="viewport" content="width=device-width, initial-scale=1">`)
	b.WriteString(`<title>微迹媒体服务器</title><style>`)
	b.WriteString(`body{margin:0;background:#f5f6f0;color:#1b2420;font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif}`)
	b.WriteString(`header{background:linear-gradient(135deg,#0a473b,#0f6b57 55%,#248a72);color:#fff;padding:28px 22px}`)
	b.WriteString(`header h1{margin:0 0 6px;font-size:24px}header p{margin:0;opacity:.85;font-size:13px}`)
	b.WriteString(`main{max-width:1080px;margin:22px auto;padding:0 16px;display:grid;grid-template-columns:repeat(auto-fill,minmax(240px,1fr));gap:14px}`)
	b.WriteString(`.card{background:#fff;border:1px solid #e2e9e3;border-radius:18px;padding:12px;box-shadow:0 8px 22px rgba(15,60,48,.06)}`)
	b.WriteString(`.thumb{width:100%;height:170px;border-radius:12px;background:#eef2ec;object-fit:contain;display:block}`)
	b.WriteString(`.name{margin:10px 0 4px;font-size:13px;font-weight:600;word-break:break-all}`)
	b.WriteString(`.meta{font-size:11px;color:#6e7a73;line-height:1.6;word-break:break-all}`)
	b.WriteString(`audio,video{width:100%;border-radius:12px;margin-top:4px}`)
	b.WriteString(`a{color:#0f6b57;text-decoration:none}a:hover{text-decoration:underline}`)
	b.WriteString(`.empty{grid-column:1/-1;text-align:center;color:#6e7a73;padding:60px 0}`)
	b.WriteString(`</style></head><body><header><h1>微迹媒体服务器</h1><p>`)
	fmt.Fprintf(&b, "已保存 %d 个二进制媒体资源 · 上传接口 POST /api/upload · 预览接口 GET /preview/{id}</p></header><main>", len(records))
	if len(records) == 0 {
		b.WriteString(`<div class="empty">还没有上传任何媒体文件</div>`)
	} else {
		for _, rec := range records {
			fileURL := "/files/" + rec.ID + rec.Ext
			previewURL := "/preview/" + rec.ID + rec.Ext
			name := html.EscapeString(rec.Name)
			if name == "" {
				name = rec.ID[:12] + rec.Ext
			}
			b.WriteString(`<div class="card">`)
			switch {
			case strings.HasPrefix(rec.Mime, "image/"):
				fmt.Fprintf(&b, `<a href="%s" target="_blank" rel="noopener"><img class="thumb" loading="lazy" src="%s" alt="%s"></a>`, previewURL, previewURL, name)
			case strings.HasPrefix(rec.Mime, "audio/"):
				fmt.Fprintf(&b, `<audio controls preload="none" src="%s"></audio>`, previewURL)
			case strings.HasPrefix(rec.Mime, "video/"):
				fmt.Fprintf(&b, `<video controls preload="metadata" src="%s"></video>`, previewURL)
			default:
				fmt.Fprintf(&b, `<a href="%s" target="_blank" rel="noopener"><div class="thumb" style="display:flex;align-items:center;justify-content:center;font-size:13px">打开文件</div></a>`, previewURL)
			}
			fmt.Fprintf(&b, `<div class="name">%s</div>`, name)
			fmt.Fprintf(&b, `<div class="meta">%s · %s · %s<br>%s</div>`, html.EscapeString(rec.Kind), html.EscapeString(rec.Mime), humanSize(rec.Size), html.EscapeString(rec.ID[:16]+"…"))
			fmt.Fprintf(&b, `<div class="meta"><a href="%s" target="_blank" rel="noopener">预览</a> · <a href="%s" download>下载</a></div>`, previewURL, fileURL+"?download=1")
			b.WriteString(`</div>`)
		}
	}
	b.WriteString(`</main></body></html>`)
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = io.WriteString(w, b.String())
}

func (s *Server) authorized(r *http.Request) bool {
	if s.cfg.Token == "" {
		return true
	}
	provided := strings.TrimSpace(r.Header.Get("X-WeTrace-Token"))
	if provided == "" {
		auth := strings.TrimSpace(r.Header.Get("Authorization"))
		if len(auth) > 7 && strings.EqualFold(auth[:7], "Bearer ") {
			provided = strings.TrimSpace(auth[7:])
		}
	}
	if provided == "" {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(provided), []byte(s.cfg.Token)) == 1
}

func (s *Server) publicBase(r *http.Request) string {
	if s.cfg.PublicBase != "" {
		return s.cfg.PublicBase
	}
	scheme := "http"
	if r.TLS != nil {
		scheme = "https"
	}
	if forwarded := strings.TrimSpace(strings.Split(r.Header.Get("X-Forwarded-Proto"), ",")[0]); forwarded != "" {
		scheme = forwarded
	}
	host := r.Host
	if host == "" {
		host = "localhost"
	}
	return scheme + "://" + host
}

func parseID(raw string) (string, bool) {
	value := strings.ToLower(strings.TrimSpace(raw))
	if dot := strings.IndexByte(value, '.'); dot >= 0 {
		ext := value[dot:]
		if !extPattern.MatchString(ext) {
			return "", false
		}
		value = value[:dot]
	}
	if !idPattern.MatchString(value) {
		return "", false
	}
	return value, true
}

func sanitizeKind(raw string) string {
	value := strings.ToLower(strings.TrimSpace(raw))
	if value == "" || !kindPattern.MatchString(value) || !validKinds[value] {
		return ""
	}
	return value
}

func kindForMime(mime string) string {
	switch {
	case mime == "image/gif" || mime == "image/webp":
		return "sticker"
	case strings.HasPrefix(mime, "image/"):
		return "image"
	case strings.HasPrefix(mime, "audio/"):
		return "voice"
	case strings.HasPrefix(mime, "video/"):
		return "video"
	default:
		return "file"
	}
}

func sanitizeName(raw string, kind string, ext string) string {
	value := strings.TrimSpace(raw)
	if value != "" {
		if idx := strings.LastIndexAny(value, `/\`); idx >= 0 {
			value = value[idx+1:]
		}
		value = unsafeName.ReplaceAllString(value, "_")
		value = strings.Trim(value, ". ")
		if runes := []rune(value); len(runes) > 100 {
			value = string(runes[:100])
		}
	}
	if value == "" {
		if kind == "" {
			kind = "media"
		}
		value = kind + ext
	}
	if !strings.HasSuffix(strings.ToLower(value), strings.ToLower(ext)) {
		value += ext
	}
	return value
}

func decodeHeaderName(raw string) string {
	value := strings.TrimSpace(raw)
	if value == "" {
		return ""
	}
	if decoded, err := url.QueryUnescape(value); err == nil {
		return decoded
	}
	return value
}

func readLimited(r io.Reader, limit int64) ([]byte, error) {
	data, err := io.ReadAll(io.LimitReader(r, limit+1))
	if err != nil {
		return nil, err
	}
	if int64(len(data)) > limit {
		return nil, errTooLarge
	}
	return data, nil
}

func humanSize(bytes int64) string {
	const unit = 1024
	if bytes < unit {
		return fmt.Sprintf("%d B", bytes)
	}
	div, exp := int64(unit), 0
	for n := bytes / unit; n >= unit; n /= unit {
		div *= unit
		exp++
	}
	return fmt.Sprintf("%.1f %cB", float64(bytes)/float64(div), "KMGTPE"[exp])
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", jsonTypeName)
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

func writeError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]any{"error": message, "status": status})
}

func withCORS(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Methods", "GET, HEAD, POST, OPTIONS")
		w.Header().Set("Access-Control-Allow-Headers", "Content-Type, Authorization, X-WeTrace-Token, X-WeTrace-Kind, X-WeTrace-Name")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

func withLogging(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
		next.ServeHTTP(rec, r)
		log.Printf("%s %s %d %s", r.Method, r.URL.Path, rec.status, time.Since(start).Round(time.Millisecond))
	})
}
