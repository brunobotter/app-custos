package main

/*
#cgo LDFLAGS: -lsqlite3
#include <sqlite3.h>
#include <stdlib.h>
*/
import "C"

import (
	"fmt"
	"unsafe"
)

type database struct{ handle *C.sqlite3 }

func connect(path string) (database, error) {
	var db database
	name := C.CString(path)
	defer C.free(unsafe.Pointer(name))
	if code := C.sqlite3_open(name, &db.handle); code != C.SQLITE_OK {
		err := db.failure(code)
		db.close()
		return database{}, err
	}
	C.sqlite3_busy_timeout(db.handle, 5000)
	return db, nil
}

func (db database) close() {
	C.sqlite3_close(db.handle)
}

func (db database) failure(code C.int) error {
	return fmt.Errorf("SQLite (%d): %s", code, C.GoString(C.sqlite3_errmsg(db.handle)))
}

func (db database) query(sql string) (string, error) {
	input := C.CString(sql)
	defer C.free(unsafe.Pointer(input))
	var stmt *C.sqlite3_stmt
	if code := C.sqlite3_prepare_v2(db.handle, input, -1, &stmt, nil); code != C.SQLITE_OK {
		return "", db.failure(code)
	}
	defer C.sqlite3_finalize(stmt)
	code := C.sqlite3_step(stmt)
	var value string
	if code == C.SQLITE_ROW {
		value = C.GoStringN((*C.char)(unsafe.Pointer(C.sqlite3_column_text(stmt, 0))), C.sqlite3_column_bytes(stmt, 0))
		code = C.sqlite3_step(stmt)
	}
	if code != C.SQLITE_DONE {
		return "", db.failure(code)
	}
	return value, nil
}
