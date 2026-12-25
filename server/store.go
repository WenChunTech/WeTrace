package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// Record 描述一份已上传的二进制媒体资源。ID 即内容的 SHA-256（十六进制），相同内容自动去重。
type Record struct {
	ID        string `json:"id"`
	Ext       string `json:"ext"`
	Mime      string `json:"mime"`
	Size      int64  `json:"size"`
	Name      string `json:"name"`
	Kind      string `json:"kind"`
	CreatedAt int64  `json:"createdAt"`
}

// SaveMeta 是保存一份新资源时附带的元数据。
type SaveMeta struct {
	Ext  string
	Mime string
	Name string
	Kind string
}

// Store 负责把上传的文件保存到磁盘，并在内存与 index.json 中维护索引。
// 文件布局：<dataDir>/files/<sha256 前 2 位>/<sha256><ext>，索引：<dataDir>/index.json。
type Store struct {
	dir   string
	mu    sync.RWMutex
	index map[string]Record
}

// OpenStore 打开（或初始化）数据目录并载入索引。
func OpenStore(dir string) (*Store, error) {
	if err := os.MkdirAll(filepath.Join(dir, "files"), 0o755); err != nil {
		return nil, err
	}
	store := &Store{dir: dir, index: make(map[string]Record)}
	data, err := os.ReadFile(filepath.Join(dir, "index.json"))
	if err == nil {
		var list []Record
		if json.Unmarshal(data, &list) == nil {
			for _, rec := range list {
				if validID(rec.ID) {
					store.index[rec.ID] = rec
				}
			}
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	return store, nil
}

// Dir 返回数据根目录。
func (s *Store) Dir() string { return s.dir }

// Path 返回某个记录的磁盘路径。
func (s *Store) Path(rec Record) string {
	return filepath.Join(s.dir, "files", rec.ID[:2], rec.ID+rec.Ext)
}

// Get 按 ID 查询记录。
func (s *Store) Get(id string) (Record, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	rec, ok := s.index[id]
	return rec, ok
}

// List 返回全部记录（按上传时间倒序）。
func (s *Store) List() []Record {
	s.mu.RLock()
	list := make([]Record, 0, len(s.index))
	for _, rec := range s.index {
		list = append(list, rec)
	}
	s.mu.RUnlock()
	for i := 0; i < len(list); i++ {
		for j := i + 1; j < len(list); j++ {
			if list[j].CreatedAt > list[i].CreatedAt {
				list[i], list[j] = list[j], list[i]
			}
		}
	}
	return list
}

// Count 返回已保存的资源数量。
func (s *Store) Count() int {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return len(s.index)
}

// Save 保存一份二进制内容；若相同内容已存在则直接复用（created=false）。
func (s *Store) Save(data []byte, meta SaveMeta) (rec Record, created bool, err error) {
	if len(data) == 0 {
		return Record{}, false, errors.New("empty content")
	}
	sum := sha256.Sum256(data)
	id := hex.EncodeToString(sum[:])

	s.mu.Lock()
	defer s.mu.Unlock()

	if existing, ok := s.index[id]; ok {
		if _, statErr := os.Stat(s.Path(existing)); statErr == nil {
			return existing, false, nil
		}
		// 索引存在但磁盘文件丢失：重新写入。
	}

	rec = Record{
		ID:        id,
		Ext:       meta.Ext,
		Mime:      meta.Mime,
		Size:      int64(len(data)),
		Name:      meta.Name,
		Kind:      meta.Kind,
		CreatedAt: time.Now().UnixMilli(),
	}
	path := s.Path(rec)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return Record{}, false, err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return Record{}, false, err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return Record{}, false, err
	}
	s.index[id] = rec
	if err := s.persistLocked(); err != nil {
		return rec, true, err
	}
	return rec, true, nil
}

// TempFile 在数据目录下的临时目录创建上传临时文件（与最终存储位于同一文件系统，便于原子重命名）。
func (s *Store) TempFile() (*os.File, error) {
	dir := filepath.Join(s.dir, "tmp")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return nil, err
	}
	return os.CreateTemp(dir, "upload-*")
}

// SaveFromTemp 把已写入临时文件并完成 SHA-256 计算的内容移入最终存储；
// 相同内容已存在时直接复用并丢弃临时文件。调用方传入的 id 必须是内容的 SHA-256 十六进制。
func (s *Store) SaveFromTemp(tmpPath string, id string, size int64, meta SaveMeta) (rec Record, created bool, err error) {
	if size <= 0 || !validID(id) {
		_ = os.Remove(tmpPath)
		return Record{}, false, errors.New("invalid content")
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	if existing, ok := s.index[id]; ok {
		if _, statErr := os.Stat(s.Path(existing)); statErr == nil {
			_ = os.Remove(tmpPath)
			return existing, false, nil
		}
		// 索引存在但磁盘文件丢失：重新写入。
	}

	rec = Record{
		ID:        id,
		Ext:       meta.Ext,
		Mime:      meta.Mime,
		Size:      size,
		Name:      meta.Name,
		Kind:      meta.Kind,
		CreatedAt: time.Now().UnixMilli(),
	}
	path := s.Path(rec)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		_ = os.Remove(tmpPath)
		return Record{}, false, err
	}
	if err := os.Rename(tmpPath, path); err != nil {
		_ = os.Remove(tmpPath)
		return Record{}, false, err
	}
	s.index[id] = rec
	if err := s.persistLocked(); err != nil {
		return rec, true, err
	}
	return rec, true, nil
}

func validID(id string) bool {
	if len(id) != 64 {
		return false
	}
	for i := 0; i < len(id); i++ {
		ch := id[i]
		if (ch < '0' || ch > '9') && (ch < 'a' || ch > 'f') {
			return false
		}
	}
	return true
}

func (s *Store) persistLocked() error {
	list := make([]Record, 0, len(s.index))
	for _, rec := range s.index {
		list = append(list, rec)
	}
	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	path := filepath.Join(s.dir, "index.json")
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}
