package main

// The CP0XR BLE service: native clients (the Spectacles Lens) scan for the
// service UUID, connect, and read the join URL from the characteristic. The
// URL is the same one the QR encodes: https://<host>/?t=<token>.
const (
	bleServiceUUID = "c87fa74c-c680-4aca-823b-6c09809b292b"
	bleURLCharUUID = "c06d56af-5130-494e-ab50-9659be173b64"
)
