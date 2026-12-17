//go:build sqlite_cgo

package catalog

import _ "github.com/mattn/go-sqlite3"

const driver = "sqlite3"
const options = "_busy_timeout=5000&_foreign_keys=1&_synchronous=FULL"
