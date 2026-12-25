package main

import (
	"bytes"
	"errors"
	"strings"
)

var errUnsupportedMedia = errors.New("unsupported media type")

// detectBinary 通过魔数识别二进制媒体类型，并返回 MIME 与推荐扩展名。
// 只接受图片、音频、视频、PDF、ZIP 与 application/octet-stream；
// 文本、HTML、JSON 等非二进制内容会被拒绝，确保服务器只保存非文本消息的二进制资源。
func detectBinary(data []byte, claimed string) (mime string, ext string, err error) {
	if len(data) == 0 {
		return "", "", errUnsupportedMedia
	}
	switch {
	case bytes.HasPrefix(data, []byte{0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}):
		return "image/png", ".png", nil
	case len(data) >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF:
		return "image/jpeg", ".jpg", nil
	case bytes.HasPrefix(data, []byte("GIF87a")) || bytes.HasPrefix(data, []byte("GIF89a")):
		return "image/gif", ".gif", nil
	case len(data) >= 12 && bytes.Equal(data[0:4], []byte("RIFF")) && bytes.Equal(data[8:12], []byte("WEBP")):
		return "image/webp", ".webp", nil
	case len(data) >= 2 && data[0] == 'B' && data[1] == 'M':
		return "image/bmp", ".bmp", nil
	case bytes.HasPrefix(data, []byte("#!AMR")):
		return "audio/amr", ".amr", nil
	case bytes.HasPrefix(data, []byte("#!SILK_V3")):
		return "audio/silk", ".silk", nil
	case len(data) > 10 && data[0] == 0x02 && bytes.HasPrefix(data[1:], []byte("#!SILK_V3")):
		return "audio/silk", ".silk", nil
	case bytes.HasPrefix(data, []byte("ID3")):
		return "audio/mpeg", ".mp3", nil
	case len(data) >= 2 && data[0] == 0xFF && (data[1]&0xE0) == 0xE0:
		return "audio/mpeg", ".mp3", nil
	case len(data) >= 12 && bytes.Equal(data[0:4], []byte("RIFF")) && bytes.Equal(data[8:12], []byte("WAVE")):
		return "audio/wav", ".wav", nil
	case len(data) >= 4 && bytes.Equal(data[0:4], []byte("OggS")):
		return "audio/ogg", ".ogg", nil
	case len(data) >= 12 && bytes.Equal(data[4:8], []byte("ftyp")):
		brand := string(data[8:12])
		if brand == "M4A " || brand == "M4B " {
			return "audio/mp4", ".m4a", nil
		}
		return "video/mp4", ".mp4", nil
	case bytes.HasPrefix(data, []byte{0x1A, 0x45, 0xDF, 0xA3}):
		return "video/webm", ".webm", nil
	case bytes.HasPrefix(data, []byte("%PDF-")):
		return "application/pdf", ".pdf", nil
	case bytes.HasPrefix(data, []byte("PK\x03\x04")):
		// docx / xlsx / pptx 等本质是 ZIP 容器：客户端声明了更具体的 Office 类型时保留声明类型。
		if base := baseMime(claimed); isSpecificApplicationMime(base) {
			return base, extForMime(base), nil
		}
		return "application/zip", ".zip", nil
	case bytes.HasPrefix(data, []byte{0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1}):
		// 旧版 Office（doc / xls / ppt）复合文档。
		if base := baseMime(claimed); isSpecificApplicationMime(base) {
			return base, extForMime(base), nil
		}
		return "application/octet-stream", ".bin", nil
	}

	// 无法从魔数判断时，仅接受客户端声明的二进制类型（明确排除 text/*、JSON、SVG 等可执行文本）。
	base := baseMime(claimed)
	switch {
	case strings.HasPrefix(base, "image/") && base != "image/svg+xml":
		return base, extForMime(base), nil
	case strings.HasPrefix(base, "audio/"):
		return base, extForMime(base), nil
	case strings.HasPrefix(base, "video/"):
		return base, extForMime(base), nil
	case isSpecificApplicationMime(base):
		return base, extForMime(base), nil
	case base == "application/octet-stream":
		return base, ".bin", nil
	}
	return "", "", errUnsupportedMedia
}

func baseMime(claimed string) string {
	return strings.ToLower(strings.TrimSpace(strings.Split(claimed, ";")[0]))
}

// isSpecificApplicationMime 判断客户端声明的 application/* 是否为可接受的二进制文件类型，
// 排除文本/脚本类（JSON、XML、JavaScript、表单、SVG）与通用 octet-stream / zip 占位。
func isSpecificApplicationMime(base string) bool {
	if !strings.HasPrefix(base, "application/") {
		return false
	}
	switch base {
	case "application/octet-stream", "application/zip", "application/x-zip-compressed",
		"application/json", "application/xml", "application/javascript",
		"application/x-javascript", "application/x-www-form-urlencoded",
		"application/xhtml+xml", "application/svg+xml":
		return false
	}
	return true
}

func extForMime(mime string) string {
	switch mime {
	case "image/png":
		return ".png"
	case "image/jpeg":
		return ".jpg"
	case "image/gif":
		return ".gif"
	case "image/webp":
		return ".webp"
	case "image/bmp":
		return ".bmp"
	case "audio/amr":
		return ".amr"
	case "audio/silk":
		return ".silk"
	case "audio/mpeg":
		return ".mp3"
	case "audio/wav", "audio/x-wav":
		return ".wav"
	case "audio/ogg":
		return ".ogg"
	case "audio/mp4":
		return ".m4a"
	case "video/mp4":
		return ".mp4"
	case "video/webm":
		return ".webm"
	case "video/quicktime":
		return ".mov"
	case "application/pdf":
		return ".pdf"
	case "application/zip", "application/x-zip-compressed":
		return ".zip"
	case "application/msword":
		return ".doc"
	case "application/vnd.openxmlformats-officedocument.wordprocessingml.document":
		return ".docx"
	case "application/vnd.ms-excel":
		return ".xls"
	case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":
		return ".xlsx"
	case "application/vnd.ms-powerpoint":
		return ".ppt"
	case "application/vnd.openxmlformats-officedocument.presentationml.presentation":
		return ".pptx"
	case "application/vnd.rar", "application/x-rar-compressed":
		return ".rar"
	case "application/x-7z-compressed":
		return ".7z"
	case "application/gzip":
		return ".gz"
	case "application/vnd.android.package-archive":
		return ".apk"
	default:
		return ".bin"
	}
}
