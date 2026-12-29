package main

import (
	"fmt"
	"syscall"
	"unsafe"
)

var sqlite = syscall.NewLazyDLL("winsqlite3.dll")
var openDB = sqlite.NewProc("sqlite3_open")
var closeDB = sqlite.NewProc("sqlite3_close")
var prepare = sqlite.NewProc("sqlite3_prepare_v2")
var step = sqlite.NewProc("sqlite3_step")
var finalize = sqlite.NewProc("sqlite3_finalize")
var column = sqlite.NewProc("sqlite3_column_text")
var columnBytes = sqlite.NewProc("sqlite3_column_bytes")
var errmsg = sqlite.NewProc("sqlite3_errmsg")

type database uintptr

func connect(path string) (database, error) {
	if err := sqlite.Load(); err != nil {
		return 0, err
	}
	name, err := syscall.BytePtrFromString(path)
	if err != nil {
		return 0, err
	}
	var db database
	rc, _, _ := openDB.Call(uintptr(unsafe.Pointer(name)), uintptr(unsafe.Pointer(&db)))
	if rc != 0 {
		err = db.failure("open", rc)
		db.close()
		return 0, err
	}
	_, err = db.query("PRAGMA busy_timeout=5000")
	if err != nil {
		db.close()
		return 0, err
	}
	return db, nil
}
func (db database) close() {
	if db != 0 {
		closeDB.Call(uintptr(db))
	}
}
func (db database) failure(op string, rc uintptr) error {
	return fmt.Errorf("SQLite %s (%d)", op, rc)
}
func (db database) query(sql string) (string, error) {
	input, err := syscall.BytePtrFromString(sql)
	if err != nil {
		return "", err
	}
	var stmt uintptr
	rc, _, _ := prepare.Call(uintptr(db), uintptr(unsafe.Pointer(input)), ^uintptr(0), uintptr(unsafe.Pointer(&stmt)), 0)
	if rc != 0 {
		return "", db.failure("prepare", rc)
	}
	defer finalize.Call(stmt)
	rc, _, _ = step.Call(stmt)
	if rc == 101 {
		return "", nil
	}
	if rc != 100 {
		return "", db.failure("step", rc)
	}
	ptr, _, _ := column.Call(stmt, 0)
	n, _, _ := columnBytes.Call(stmt, 0)
	value := string(unsafe.Slice((*byte)(unsafe.Pointer(ptr)), int(n)))
	rc, _, _ = step.Call(stmt)
	if rc != 101 {
		return "", db.failure("finish", rc)
	}
	return value, nil
}
