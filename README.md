# Zero Lag Live Studio

**Zero Lag Live Studio** is a high-performance Android live-streaming application built with Kotlin, Jetpack Compose, MediaCodec, and a custom RTMP/RTMPS broadcast engine.

## Features

- **Custom RTMP / RTMPS Live Broadcast**: Stream directly to any RTMP or secure RTMPS endpoint with encrypted stream key storage via Android Keystore.
- **Hardware-Accelerated Surface Encoding**: Direct Surface-input H.264 video encoding via `MediaCodec` with zero CPU YUV/ARGB pixel processing overhead.
- **MediaProjection Mobile Screen Capture**: Native Android screen capture with aspect-ratio preserving display metrics scaling and letterbox/pillarbox canvas compositing.
- **Live Audio Mixer**: Dual-channel PCM audio mixing combining microphone input and internal device game/app audio (API 29+) with real-time RMS level meters, mute toggles, and volume sliders.
- **Dynamic Adaptive Bitrate (ABR)**: Real-time network congestion monitoring with automatic bitrate scaling down to 40% of target and frame dropping to maintain broadcast stability.
- **Secure Architecture**: AES-256 GCM stream key encryption via Android Keystore without fallback plain Base64 storage, and TLS hostname verification for RTMPS connections.

## Requirements

- Android 7.0 (API Level 24) or higher
- Android 10 (API Level 29) required for internal game/app audio capture
- Android Studio Ladybug or newer
