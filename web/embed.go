// Package web embeds the XR frontend so the device needs only one binary.
package web

import "embed"

//go:embed index.html js vendor
var FS embed.FS
