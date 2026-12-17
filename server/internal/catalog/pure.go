//go:build !sqlite_cgo

package catalog

import _ "modernc.org/sqlite"

const driver = "sqlite"
const options = "_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)&_pragma=synchronous(FULL)"
