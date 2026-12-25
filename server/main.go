package main

import (
	"context"
	"errors"
	"flag"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const version = "1.1.0"

const defaultMaxUploadMB = 1024

// Config 是服务器运行配置，可通过环境变量或命令行参数指定。
type Config struct {
	Addr        string
	DataDir     string
	PublicBase  string
	Token       string
	MaxUploadMB int64
}

func envOr(key, fallback string) string {
	if value := strings.TrimSpace(os.Getenv(key)); value != "" {
		return value
	}
	return fallback
}

func maxUploadFromEnv() int64 {
	maxMB := int64(defaultMaxUploadMB)
	if raw := strings.TrimSpace(os.Getenv("WETRACE_MAX_MB")); raw != "" {
		if parsed, err := strconv.ParseInt(raw, 10, 64); err == nil && parsed > 0 && parsed <= 1024 {
			maxMB = parsed
		}
	}
	return maxMB
}

func loadConfig() Config {
	maxMB := maxUploadFromEnv()
	cfg := Config{
		Addr:        envOr("WETRACE_ADDR", ":8080"),
		DataDir:     envOr("WETRACE_DATA_DIR", "./data"),
		PublicBase:  strings.TrimRight(envOr("WETRACE_PUBLIC_BASE", ""), "/"),
		Token:       envOr("WETRACE_TOKEN", ""),
		MaxUploadMB: maxMB,
	}
	flag.StringVar(&cfg.Addr, "addr", cfg.Addr, "监听地址，例如 :8080")
	flag.StringVar(&cfg.DataDir, "data", cfg.DataDir, "数据保存目录")
	flag.StringVar(&cfg.PublicBase, "public-base", cfg.PublicBase, "对外访问地址前缀，例如 http://192.168.1.10:8080（留空则按请求 Host 生成）")
	flag.StringVar(&cfg.Token, "token", cfg.Token, "上传令牌（可选；设置后上传需携带 Authorization: Bearer <token> 或 X-WeTrace-Token）")
	flag.Int64Var(&cfg.MaxUploadMB, "max-mb", cfg.MaxUploadMB, "单个文件大小上限（MB，1~1024）")
	showVersion := flag.Bool("version", false, "打印版本号后退出")
	flag.Parse()
	if *showVersion {
		println("wetrace-server", version)
		os.Exit(0)
	}
	if cfg.MaxUploadMB <= 0 || cfg.MaxUploadMB > 1024 {
		cfg.MaxUploadMB = defaultMaxUploadMB
	}
	cfg.PublicBase = strings.TrimRight(strings.TrimSpace(cfg.PublicBase), "/")
	return cfg
}

func main() {
	cfg := loadConfig()
	server, err := NewServer(cfg)
	if err != nil {
		log.Fatalf("初始化失败：%v", err)
	}
	httpServer := &http.Server{
		Addr:              cfg.Addr,
		Handler:           server.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
		// 单个文件上限 1 GB：移动网络下上传/下载大视频可能持续较长时间，因此放宽读写超时。
		ReadTimeout:  30 * time.Minute,
		WriteTimeout: 30 * time.Minute,
		IdleTimeout:  2 * time.Minute,
	}

	go func() {
		log.Printf("wetrace-server %s 已启动：监听 %s，数据目录 %s，上传上限 %d MB，上传令牌：%s",
			version, cfg.Addr, cfg.DataDir, cfg.MaxUploadMB, tokenState(cfg.Token))
		if err := httpServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Fatalf("服务启动失败：%v", err)
		}
	}()

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	<-stop
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = httpServer.Shutdown(ctx)
	log.Println("wetrace-server 已停止")
}

func tokenState(token string) string {
	if token == "" {
		return "未设置（开放上传，仅建议在本机或可信局域网使用）"
	}
	return "已启用"
}
