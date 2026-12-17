package com.zerolag.livestudio.streaming.service

/**
 * Self-contained mobile-friendly dark theme HTML control + info page served at GET /.
 * Uses zero external libraries/CDNs; all CSS, SVG icons, and JS are inlined.
 *
 * Security notes:
 * - Designed strictly for local network (LAN/Hotspot) HTTP usage; requires the access key in every request.
 * - Some WiFi routers enable guest/AP client isolation; if unreachable on WiFi, use the phone's hotspot.
 */
internal fun buildRemoteControlHtml(style: String = "DEFAULT"): String = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
<title>KU LIVE — Remote Live View</title>
<style>
  :root {
    --bg: #0B0F1A;
    --card: #141A2A;
    --card-border: #2B3654;
    --surface: #1B2338;
    --text: #F1F5F9;
    --muted: #94A3B8;
    --purple: #6525F5;
    --blue: #873EFF;
    --red: #EA4560;
    --green: #20B878;
    --amber: #F59E0B;
  }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body {
    margin: 0;
    padding: 16px;
    background: var(--bg);
    color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    line-height: 1.4;
  }
  .wrap { max-width: 540px; margin: 0 auto; display: flex; flex-direction: column; gap: 14px; position: relative; }
  .app-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 4px 2px 2px 2px;
  }
  .header-titles { display: flex; flex-direction: column; }
  .header-sub { font-size: 11px; font-weight: 700; color: var(--muted); letter-spacing: 0.5px; text-transform: uppercase; }
  .header-title { margin: 0; font-size: 20px; font-weight: 800; letter-spacing: 0.2px; color: var(--text); }
  .tab-bar {
    position: sticky;
    top: 8px;
    z-index: 20;
    display: flex;
    gap: 8px;
    padding: 6px;
    border-radius: 14px;
    background: rgba(20, 26, 42, 0.94);
    border: 1px solid var(--card-border);
    backdrop-filter: blur(8px);
  }
  .tab-btn {
    flex: 1 1 0;
    width: 50%;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
    padding: 11px 12px;
    border: 1px solid transparent;
    border-radius: 10px;
    background: transparent;
    color: var(--muted);
    font-size: 14px;
    font-weight: 700;
    cursor: pointer;
    transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
  }
  .tab-btn svg { width: 17px; height: 17px; flex-shrink: 0; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; stroke-linejoin: round; }
  .tab-btn.active {
    background: rgba(101, 37, 245, 0.28);
    border-color: var(--purple);
    color: #E9DFFF;
  }
  .view-pane { display: flex; flex-direction: column; gap: 14px; }
  .view-pane.hidden { display: none; }
  .banner {
    display: none;
    padding: 12px 14px;
    border-radius: 12px;
    background: rgba(245, 158, 11, 0.16);
    border: 1px solid rgba(245, 158, 11, 0.55);
    color: #FCD34D;
    font-size: 13px;
    font-weight: 600;
    text-align: center;
  }
  .banner.show { display: block; }
  .card {
    background: var(--card);
    border: 1px solid var(--card-border);
    border-radius: 16px;
    padding: 16px;
  }
  .topbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
  }
  .brand { font-size: 15px; font-weight: 700; letter-spacing: 0.2px; }
  .status-row { display: flex; align-items: center; gap: 10px; margin-top: 4px; flex-wrap: wrap; }
  .pill {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 4px 10px;
    border-radius: 999px;
    font-size: 12px;
    font-weight: 800;
    letter-spacing: 0.6px;
    background: #1E293B;
    color: var(--muted);
  }
  .pill.live {
    background: rgba(234, 69, 96, 0.2);
    color: #EA4560;
    border: 1px solid rgba(234, 69, 96, 0.55);
  }
  .pill.paused {
    background: rgba(245, 158, 11, 0.2);
    color: #FCD34D;
    border: 1px solid rgba(245, 158, 11, 0.5);
  }
  .pill.reconnecting {
    background: rgba(245, 158, 11, 0.22);
    color: #FBBF24;
    border: 1px solid rgba(245, 158, 11, 0.6);
  }
  .pill.connected {
    background: rgba(32, 184, 120, 0.2);
    color: #20B878;
    border: 1px solid rgba(32, 184, 120, 0.5);
  }
  .dot { width: 8px; height: 8px; border-radius: 50%; background: currentColor; }
  .btn {
    border: 0;
    border-radius: 12px;
    padding: 12px 16px;
    font-size: 14px;
    font-weight: 700;
    cursor: pointer;
    color: var(--text);
    background: var(--surface);
    transition: transform 0.08s ease, opacity 0.15s ease;
  }
  .btn:active { transform: scale(0.98); }
  .btn:disabled { opacity: 0.5; cursor: not-allowed; }
  .btn-pause { background: var(--surface); border: 1px solid var(--card-border); min-width: 96px; }
  .btn-pause.paused { background: rgba(32, 184, 120, 0.2); border-color: rgba(32, 184, 120, 0.5); color: #20B878; }
  .status-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }
  .btn-reconnect { background: rgba(101, 37, 245, 0.22); border: 1px solid var(--purple); color: #E9DFFF; min-width: 108px; }
  .section-title {
    font-size: 12px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.8px;
    color: var(--muted);
    margin: 0 0 12px 0;
  }
  .scene-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(135px, 1fr));
    gap: 10px;
  }
  .scene-btn {
    text-align: left;
    padding: 13px 12px;
    border-radius: 12px;
    background: var(--surface);
    border: 1px solid var(--card-border);
    color: var(--text);
    font-size: 14px;
    font-weight: 600;
    cursor: pointer;
  }
  .scene-btn.active {
    background: rgba(101, 37, 245, 0.24);
    border-color: var(--purple);
    color: #E9DFFF;
  }
  @keyframes zlShimmer {
    0% { background-position: -300px 0; }
    100% { background-position: 300px 0; }
  }
  .skeleton {
    background: linear-gradient(90deg, #141A2A 25%, #1B2338 50%, #141A2A 75%);
    background-size: 600px 100%;
    animation: zlShimmer 1.1s infinite linear;
    border-radius: 12px;
  }
  .skeleton-scene {
    height: 46px;
  }
  .mic-toggle {
    width: 100%;
    padding: 16px;
    font-size: 16px;
    border-radius: 14px;
    background: rgba(101, 37, 245, 0.24);
    border: 1px solid var(--purple);
    margin-bottom: 14px;
  }
  .mic-toggle.muted {
    background: rgba(245, 158, 11, 0.2);
    border-color: var(--amber);
    color: #FCD34D;
  }
  .slider-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    font-size: 13px;
    font-weight: 600;
    margin-bottom: 8px;
  }
  .val-chip {
    font-variant-numeric: tabular-nums;
    color: #E9DFFF;
    font-weight: 700;
  }
  input[type=range] {
    width: 100%;
    height: 34px;
    accent-color: var(--purple);
    cursor: pointer;
  }
  .btn-stop {
    width: 100%;
    background: var(--red);
    color: #FFFFFF;
    padding: 15px;
    font-size: 15px;
  }
  .confirm-box {
    display: none;
    margin-top: 12px;
    padding: 12px;
    border-radius: 12px;
    background: rgba(234, 69, 96, 0.14);
    border: 1px solid rgba(234, 69, 96, 0.45);
  }
  .confirm-box.show { display: block; }
  .confirm-text { font-size: 13px; font-weight: 600; margin-bottom: 10px; color: #F1F5F9; }
  .confirm-actions { display: flex; gap: 10px; }
  .confirm-actions .btn { flex: 1; }
  .btn-confirm-yes { background: var(--red); color: #FFFFFF; }
  .info-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
  .info-card {
    background: var(--card);
    border: 1px solid var(--card-border);
    border-radius: 14px;
    padding: 12px 13px;
    display: flex;
    flex-direction: column;
    gap: 6px;
    min-width: 0;
  }
  .info-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
  }
  .info-label {
    font-size: 11px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.6px;
    color: var(--muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .status-dot {
    width: 9px;
    height: 9px;
    border-radius: 50%;
    flex-shrink: 0;
    background: var(--muted);
  }
  .status-dot.green { background: var(--green); box-shadow: 0 0 8px rgba(34, 197, 94, 0.6); }
  .status-dot.yellow { background: var(--amber); box-shadow: 0 0 8px rgba(245, 158, 11, 0.55); }
  .status-dot.red { background: var(--red); box-shadow: 0 0 8px rgba(239, 68, 68, 0.6); }
  .info-val {
    font-size: 18px;
    font-weight: 800;
    font-variant-numeric: tabular-nums;
    color: var(--text);
    word-break: break-word;
  }
  .info-val.green { color: #86EFAC; }
  .info-val.yellow { color: #FCD34D; }
  .info-val.red { color: #FCA5A5; }
  .info-sub {
    font-size: 11px;
    color: var(--muted);
    line-height: 1.35;
    word-break: break-word;
  }
  .audio-bars { display: flex; flex-direction: column; gap: 6px; margin-top: 2px; }
  .audio-row { display: flex; align-items: center; gap: 6px; font-size: 11px; color: var(--muted); }
  .audio-row span:first-child { width: 34px; flex-shrink: 0; }
  .bar-track {
    flex: 1;
    height: 7px;
    border-radius: 999px;
    background: var(--surface);
    overflow: hidden;
  }
  .bar-fill {
    height: 100%;
    width: 0%;
    border-radius: 999px;
    background: linear-gradient(90deg, var(--green), var(--amber) 80%, var(--red));
    transition: width 0.12s linear;
  }
  .hint { font-size: 11px; color: var(--muted); text-align: center; padding-bottom: 12px; }

  /* Colourful Studio Look overrides (DEFAULT stays 100% untouched) */
  body[data-style="COLOURFUL"] {
    background:
      radial-gradient(circle at 12% 4%, rgba(135, 62, 255, 0.24), transparent 44%),
      radial-gradient(circle at 90% 14%, rgba(236, 72, 153, 0.18), transparent 42%),
      radial-gradient(circle at 50% 96%, rgba(6, 182, 212, 0.14), transparent 48%),
      #0B091A;
  }
  body[data-style="COLOURFUL"] .header-sub {
    color: #38BDF8;
    letter-spacing: 0.9px;
  }
  body[data-style="COLOURFUL"] .header-title {
    background: linear-gradient(90deg, #F8FAFC 0%, #E9D5FF 55%, #FBCFE8 100%);
    -webkit-background-clip: text;
    -webkit-text-fill-color: transparent;
  }
  body[data-style="COLOURFUL"] .tab-bar {
    background: linear-gradient(135deg, rgba(24, 20, 48, 0.94), rgba(18, 22, 42, 0.94));
    border-color: rgba(139, 92, 246, 0.42);
    box-shadow: 0 8px 24px rgba(10, 6, 28, 0.45);
  }
  body[data-style="COLOURFUL"] .tab-btn.active {
    background: linear-gradient(135deg, #6525F5 0%, #873EFF 52%, #EC4899 100%);
    border-color: rgba(236, 72, 153, 0.6);
    color: #FFFFFF;
    box-shadow: 0 4px 14px rgba(135, 62, 255, 0.35);
  }
  body[data-style="COLOURFUL"] .card {
    background: linear-gradient(160deg, rgba(26, 22, 52, 0.94), rgba(18, 22, 40, 0.96));
    border-color: rgba(139, 92, 246, 0.32);
    box-shadow: 0 10px 26px rgba(8, 5, 22, 0.35);
  }
  body[data-style="COLOURFUL"] .btn-reconnect {
    background: linear-gradient(135deg, rgba(101, 37, 245, 0.36), rgba(6, 182, 212, 0.28));
    border-color: rgba(56, 189, 248, 0.65);
    color: #E0F2FE;
  }
  body[data-style="COLOURFUL"] .scene-btn {
    background: rgba(28, 26, 54, 0.88);
    border-color: rgba(148, 163, 184, 0.24);
  }
  body[data-style="COLOURFUL"] .scene-btn.active {
    background: linear-gradient(135deg, rgba(101, 37, 245, 0.42), rgba(236, 72, 153, 0.32));
    border-color: #A855F7;
    color: #FFFFFF;
    box-shadow: 0 4px 14px rgba(168, 85, 247, 0.26);
  }
  body[data-style="COLOURFUL"] .mic-toggle {
    background: linear-gradient(135deg, rgba(16, 185, 129, 0.28), rgba(6, 182, 212, 0.26));
    border-color: rgba(52, 211, 153, 0.65);
    color: #ECFDF5;
  }
  body[data-style="COLOURFUL"] .mic-toggle.muted {
    background: linear-gradient(135deg, rgba(245, 158, 11, 0.28), rgba(234, 69, 96, 0.24));
    border-color: rgba(251, 191, 36, 0.7);
    color: #FEF3C7;
  }
  body[data-style="COLOURFUL"] .val-chip {
    color: #F5D0FE;
  }
  body[data-style="COLOURFUL"] input[type=range] {
    accent-color: #EC4899;
  }
  body[data-style="COLOURFUL"] .btn-stop,
  body[data-style="COLOURFUL"] .btn-confirm-yes {
    background: linear-gradient(135deg, #EA4560 0%, #EC4899 100%);
    box-shadow: 0 6px 18px rgba(234, 69, 96, 0.32);
  }
  body[data-style="COLOURFUL"] .info-card {
    background: linear-gradient(165deg, rgba(26, 22, 52, 0.94), rgba(18, 22, 40, 0.96));
    border-color: rgba(139, 92, 246, 0.28);
    border-top: 2px solid rgba(139, 92, 246, 0.72);
  }
  body[data-style="COLOURFUL"] .info-card:nth-child(4n+2) {
    border-top-color: rgba(6, 182, 212, 0.78);
  }
  body[data-style="COLOURFUL"] .info-card:nth-child(4n+3) {
    border-top-color: rgba(236, 72, 153, 0.78);
  }
  body[data-style="COLOURFUL"] .info-card:nth-child(4n+4) {
    border-top-color: rgba(32, 184, 120, 0.78);
  }
  body[data-style="COLOURFUL"] .bar-fill {
    background: linear-gradient(90deg, #20B878 0%, #06B6D4 45%, #873EFF 78%, #EC4899 100%);
  }
  body[data-style="COLOURFUL"] .skeleton {
    background: linear-gradient(90deg, #191534 25%, #2B2155 50%, #191534 75%);
    background-size: 600px 100%;
  }

  /* Fresh Studio Look overrides (flat, bright, purple, ZERO gradients) */
  body[data-style="FRESH"] {
    --bg: #12101F;
    --card: #1C1930;
    --card-border: #2D274D;
    --surface: #25213D;
    --text: #F8F7FC;
    --muted: #A7A2C2;
    --purple: #6A2FB4;
    --blue: #13B6F4;
    --red: #EA4560;
    --green: #22C55E;
    --amber: #FFC93C;
    --orange: #FF8947;
    --pink: #F2127F;
    background: var(--bg);
    color: var(--text);
  }
  body[data-style="FRESH"] .app-header {
    background: #4A238A;
    border-radius: 20px;
    padding: 16px 18px;
    box-shadow: 0 6px 18px rgba(0, 0, 0, 0.25);
  }
  body[data-style="FRESH"] .header-sub {
    color: #E6DCFF;
    letter-spacing: 0.9px;
  }
  body[data-style="FRESH"] .header-title {
    color: #FFFFFF;
  }
  body[data-style="FRESH"] .tab-bar {
    background: var(--card);
    border: 1px solid var(--card-border);
    border-radius: 18px;
    box-shadow: 0 6px 18px rgba(0, 0, 0, 0.25);
    backdrop-filter: none;
  }
  body[data-style="FRESH"] .tab-btn {
    border-radius: 13px;
    color: var(--muted);
  }
  body[data-style="FRESH"] .tab-btn.active {
    background: #6A2FB4;
    border-color: #6A2FB4;
    color: #FFFFFF;
  }
  body[data-style="FRESH"] .card {
    background: var(--card);
    border: 1px solid var(--card-border);
    border-radius: 20px;
    box-shadow: 0 6px 18px rgba(0, 0, 0, 0.22);
  }
  body[data-style="FRESH"] .btn-pause {
    background: #FF8947;
    border: 1px solid #FF8947;
    color: #FFFFFF;
  }
  body[data-style="FRESH"] .btn-pause.paused {
    background: #22C55E;
    border-color: #22C55E;
    color: #FFFFFF;
  }
  body[data-style="FRESH"] .btn-reconnect {
    background: #13B6F4;
    border: 1px solid #13B6F4;
    color: #FFFFFF;
  }
  body[data-style="FRESH"] .scene-btn {
    background: var(--surface);
    border: 1px solid var(--card-border);
    border-radius: 14px;
    color: var(--text);
  }
  body[data-style="FRESH"] .scene-btn.active {
    background: #6A2FB4;
    border-color: #6A2FB4;
    color: #FFFFFF;
  }
  body[data-style="FRESH"] .mic-toggle {
    background: rgba(34, 197, 94, 0.16);
    border: 1px solid #22C55E;
    color: #86EFAC;
    border-radius: 16px;
  }
  body[data-style="FRESH"] .mic-toggle.muted {
    background: rgba(255, 137, 71, 0.18);
    border-color: #FF8947;
    color: #FDBA74;
  }
  body[data-style="FRESH"] .val-chip {
    color: #D8B4FE;
  }
  body[data-style="FRESH"] input[type=range] {
    accent-color: #6A2FB4;
    background: transparent;
  }
  body[data-style="FRESH"] input[type=range]::-webkit-slider-runnable-track {
    height: 6px;
    border-radius: 999px;
    background: var(--card-border);
  }
  body[data-style="FRESH"] input[type=range]::-webkit-slider-thumb {
    -webkit-appearance: none;
    appearance: none;
    width: 18px;
    height: 18px;
    margin-top: -6px;
    border-radius: 50%;
    background: #FFFFFF;
    border: 3px solid #6A2FB4;
  }
  body[data-style="FRESH"] input[type=range]::-moz-range-track {
    height: 6px;
    border-radius: 999px;
    background: var(--card-border);
  }
  body[data-style="FRESH"] input[type=range]::-moz-range-thumb {
    width: 18px;
    height: 18px;
    border-radius: 50%;
    background: #FFFFFF;
    border: 3px solid #6A2FB4;
  }
  body[data-style="FRESH"] .btn-stop,
  body[data-style="FRESH"] .btn-confirm-yes {
    background: #EA4560;
    color: #FFFFFF;
    border-radius: 16px;
  }
  body[data-style="FRESH"] .info-card {
    background: var(--card);
    border: 1px solid var(--card-border);
    border-radius: 20px;
    box-shadow: 0 6px 18px rgba(0, 0, 0, 0.22);
    position: relative;
  }
  body[data-style="FRESH"] .info-label {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }
  body[data-style="FRESH"] .info-label::before {
    content: "";
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: #6A2FB4;
    flex-shrink: 0;
  }
  body[data-style="FRESH"] .info-card:nth-child(5n+2) .info-label::before { background: #FF8947; }
  body[data-style="FRESH"] .info-card:nth-child(5n+3) .info-label::before { background: #13B6F4; }
  body[data-style="FRESH"] .info-card:nth-child(5n+4) .info-label::before { background: #F2127F; }
  body[data-style="FRESH"] .info-card:nth-child(5n+5) .info-label::before { background: #22C55E; }
  body[data-style="FRESH"] .status-dot.green { box-shadow: none; background: #22C55E; }
  body[data-style="FRESH"] .status-dot.yellow { box-shadow: none; background: #FFC93C; }
  body[data-style="FRESH"] .status-dot.red { box-shadow: none; background: #EA4560; }
  body[data-style="FRESH"] .bar-track {
    background: var(--card-border);
  }
  body[data-style="FRESH"] .bar-fill {
    background: #22C55E;
  }
  body[data-style="FRESH"] #barMic {
    background: #6A2FB4;
  }
  body[data-style="FRESH"] #barGame {
    background: #13B6F4;
  }
  @keyframes zlPulse {
    0%, 100% { opacity: 0.55; }
    50% { opacity: 1; }
  }
  body[data-style="FRESH"] .skeleton {
    background: var(--surface);
    animation: zlPulse 1.1s infinite ease-in-out;
  }
  @media (prefers-color-scheme: light) {
    body[data-style="FRESH"] {
      --bg: #F1F2F8;
      --card: #FFFFFF;
      --card-border: #E2E5F1;
      --surface: #F7F8FC;
      --text: #1B1E2E;
      --muted: #6C738A;
    }
    body[data-style="FRESH"] .app-header {
      background: #6A2FB4;
      box-shadow: 0 6px 18px rgba(74, 35, 138, 0.16);
    }
    body[data-style="FRESH"] .tab-bar,
    body[data-style="FRESH"] .card,
    body[data-style="FRESH"] .info-card {
      box-shadow: 0 6px 18px rgba(27, 30, 46, 0.06);
    }
    body[data-style="FRESH"] .pill {
      background: #EFE8FB;
      color: #4A238A;
    }
    body[data-style="FRESH"] .pill.live {
      background: #FEE2E8;
      color: #C81E3A;
      border-color: #EA4560;
    }
    body[data-style="FRESH"] .pill.paused,
    body[data-style="FRESH"] .pill.reconnecting {
      background: #FEF3C7;
      color: #92400E;
      border-color: #F59E0B;
    }
    body[data-style="FRESH"] .pill.connected {
      background: #DCFCE7;
      color: #166534;
      border-color: #22C55E;
    }
    body[data-style="FRESH"] .mic-toggle {
      background: #DCFCE7;
      color: #166534;
    }
    body[data-style="FRESH"] .mic-toggle.muted {
      background: #FFEDD5;
      color: #9A3412;
    }
    body[data-style="FRESH"] .val-chip {
      color: #6A2FB4;
    }
    body[data-style="FRESH"] .banner {
      background: #FEF3C7;
      color: #92400E;
      border-color: #F59E0B;
    }
    body[data-style="FRESH"] .confirm-box {
      background: #FEE2E8;
      border-color: #EA4560;
    }
    body[data-style="FRESH"] .confirm-text {
      color: #1B1E2E;
    }
    body[data-style="FRESH"] .info-val.green { color: #15803D; }
    body[data-style="FRESH"] .info-val.yellow { color: #B45309; }
    body[data-style="FRESH"] .info-val.red { color: #DC2626; }
  }
</style>
</head>
<body data-style="$style">
<div class="wrap">
  <header class="app-header">
    <div class="header-titles">
      <div class="header-sub">KU LIVE</div>
      <h1 id="pageTitle" class="header-title">Remote</h1>
    </div>
  </header>

  <nav class="tab-bar" role="tablist" aria-label="Remote views">
    <button id="tabRemoteBtn" class="tab-btn active" type="button" data-tab="remote" role="tab" aria-selected="true">
      <svg viewBox="0 0 24 24"><line x1="4" y1="21" x2="4" y2="14"></line><line x1="4" y1="10" x2="4" y2="3"></line><line x1="12" y1="21" x2="12" y2="12"></line><line x1="12" y1="8" x2="12" y2="3"></line><line x1="20" y1="21" x2="20" y2="16"></line><line x1="20" y1="12" x2="20" y2="3"></line><line x1="1" y1="14" x2="7" y2="14"></line><line x1="9" y1="8" x2="15" y2="8"></line><line x1="17" y1="16" x2="23" y2="16"></line></svg>
      <span>Remote</span>
    </button>
    <button id="tabInfoBtn" class="tab-btn" type="button" data-tab="info" role="tab" aria-selected="false">
      <svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="10"></circle><line x1="12" y1="16" x2="12" y2="12"></line><line x1="12" y1="8" x2="12.01" y2="8"></line></svg>
      <span>Info</span>
    </button>
  </nav>

  <div id="connBanner" class="banner">Connection lost — retrying...</div>

  <div id="remoteView" class="view-pane">
    <div class="card">
      <div class="topbar">
        <div>
          <div class="brand">Broadcast Status</div>
          <div class="status-row">
            <span id="livePill" class="pill"><span class="dot"></span><span id="liveText">OFFLINE</span></span>
            <span id="modePill" class="pill" style="display:none;">Landscape</span>
            <span id="connectedPill" class="pill connected" style="display:none;">Connected</span>
            <span id="pausedPill" class="pill paused" style="display:none;">PAUSED</span>
          </div>
        </div>
        <div class="status-actions">
          <button id="pauseBtn" class="btn btn-pause" type="button">Pause</button>
          <button id="reconnectBtn" class="btn btn-reconnect" type="button">Reconnect</button>
        </div>
      </div>
    </div>

    <div class="card">
      <p class="section-title">Scenes</p>
      <div id="sceneGrid" class="scene-grid">
        <div class="skeleton skeleton-scene" aria-hidden="true"></div>
        <div class="skeleton skeleton-scene" aria-hidden="true"></div>
        <div class="skeleton skeleton-scene" aria-hidden="true"></div>
      </div>
    </div>

    <div class="card">
      <p class="section-title">Microphone</p>
      <button id="micMuteBtn" class="btn mic-toggle" type="button">Mic Active — Tap to Mute</button>
      <div class="slider-head">
        <span>Mic Volume</span>
        <span id="micVolLabel" class="val-chip">100%</span>
      </div>
      <input id="micVolSlider" type="range" min="0" max="200" value="100">
    </div>

    <div class="card">
      <p class="section-title">Game / Internal Audio</p>
      <div class="slider-head">
        <span>Game Volume</span>
        <span id="gameVolLabel" class="val-chip">80%</span>
      </div>
      <input id="gameVolSlider" type="range" min="0" max="100" value="80">
    </div>

    <div id="stopCard" class="card" style="display:none;">
      <p class="section-title">Broadcast Control</p>
      <button id="stopBtn" class="btn btn-stop" type="button">Stop</button>
      <div id="stopConfirm" class="confirm-box">
        <div class="confirm-text">Stop live stream?</div>
        <div class="confirm-actions">
          <button id="stopYesBtn" class="btn btn-confirm-yes" type="button">Yes, Stop</button>
          <button id="stopNoBtn" class="btn" type="button">Cancel</button>
        </div>
      </div>
    </div>
  </div>

  <div id="infoView" class="view-pane hidden">
    <div id="infoGrid" class="info-grid">
      <div class="info-card">
        <div class="info-head"><span class="info-label">Stream Health</span><span id="dotHealth" class="status-dot"></span></div>
        <div id="valHealth" class="info-val">--</div>
        <div id="subHealth" class="info-sub">--</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">FPS</span><span id="dotFps" class="status-dot"></span></div>
        <div id="valFps" class="info-val">--</div>
        <div id="subFps" class="info-sub">Encoded / Target</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Dropped Frames</span><span id="dotDrops" class="status-dot"></span></div>
        <div id="valDrops" class="info-val">--</div>
        <div id="subDrops" class="info-sub">Session drops</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Bitrate</span><span id="dotBitrate" class="status-dot"></span></div>
        <div id="valBitrate" class="info-val">--</div>
        <div id="subBitrate" class="info-sub">Current / Target</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Network</span><span id="dotNetwork" class="status-dot"></span></div>
        <div id="valNetwork" class="info-val">--</div>
        <div id="subNetwork" class="info-sub">--</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Phone Battery</span><span id="dotBattery" class="status-dot"></span></div>
        <div id="valBattery" class="info-val">--</div>
        <div id="subBattery" class="info-sub">--</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Uptime</span><span id="dotUptime" class="status-dot"></span></div>
        <div id="valUptime" class="info-val">00:00:00</div>
        <div id="subUptime" class="info-sub">OFFLINE</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Reconnects</span><span id="dotReconnects" class="status-dot"></span></div>
        <div id="valReconnects" class="info-val">0</div>
        <div id="subReconnects" class="info-sub">No disconnects</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Thermal</span><span id="dotThermal" class="status-dot"></span></div>
        <div id="valThermal" class="info-val">--</div>
        <div id="subThermal" class="info-sub">Device temp state</div>
      </div>

      <div id="cardPerfLevel" class="info-card" style="display:none;">
        <div class="info-head"><span class="info-label">Performance</span><span id="dotPerf" class="status-dot"></span></div>
        <div id="valPerf" class="info-val">--</div>
        <div id="subPerf" class="info-sub">Adaptive level</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Memory</span><span id="dotMemory" class="status-dot"></span></div>
        <div id="valMemory" class="info-val">--</div>
        <div id="subMemory" class="info-sub">--</div>
      </div>

      <div class="info-card">
        <div class="info-head"><span class="info-label">Audio</span><span id="dotAudio" class="status-dot green"></span></div>
        <div class="audio-bars">
          <div class="audio-row">
            <span>Mic</span>
            <div class="bar-track"><div id="barMic" class="bar-fill"></div></div>
          </div>
          <div class="audio-row">
            <span>Game</span>
            <div class="bar-track"><div id="barGame" class="bar-fill"></div></div>
          </div>
        </div>
        <div id="subAudio" class="info-sub">Mic 0% • Game 0%</div>
      </div>
    </div>
  </div>

  <div class="hint">Same-network HTTP Remote Live View • Updates every 1s</div>
</div>

<script>
(function() {
  const params = new URLSearchParams(window.location.search);
  const ACCESS_KEY = params.get('key') || '';
  const TAB_STORAGE_KEY = 'zl_remote_tab';

  const pageTitle = document.getElementById('pageTitle');
  const tabRemoteBtn = document.getElementById('tabRemoteBtn');
  const tabInfoBtn = document.getElementById('tabInfoBtn');
  const remoteView = document.getElementById('remoteView');
  const infoView = document.getElementById('infoView');

  const connBanner = document.getElementById('connBanner');
  const livePill = document.getElementById('livePill');
  const liveText = document.getElementById('liveText');
  const modePill = document.getElementById('modePill');
  const connectedPill = document.getElementById('connectedPill');
  const pausedPill = document.getElementById('pausedPill');
  const pauseBtn = document.getElementById('pauseBtn');
  const reconnectBtn = document.getElementById('reconnectBtn');
  const sceneGrid = document.getElementById('sceneGrid');
  const micMuteBtn = document.getElementById('micMuteBtn');
  const micVolSlider = document.getElementById('micVolSlider');
  const micVolLabel = document.getElementById('micVolLabel');
  const gameVolSlider = document.getElementById('gameVolSlider');
  const gameVolLabel = document.getElementById('gameVolLabel');
  const stopCard = document.getElementById('stopCard');
  const stopBtn = document.getElementById('stopBtn');
  const stopConfirm = document.getElementById('stopConfirm');
  const stopYesBtn = document.getElementById('stopYesBtn');
  const stopNoBtn = document.getElementById('stopNoBtn');

  let activeTab = 'remote';
  let currentState = {
    live: false,
    reconnecting: false,
    reconnectAttempt: 0,
    reconnectNextInSec: 0,
    justReconnectedMessage: null,
    paused: false,
    micMuted: false,
    micVolume: 100,
    gameVolume: 80,
    scenes: [],
    activeSceneId: null,
    allowRemoteStop: false
  };
  let micDragging = false;
  let gameDragging = false;

  function readInitialTab() {
    const hash = (window.location.hash || '').replace('#', '').toLowerCase();
    if (hash === 'info' || hash === 'remote') return hash;
    try {
      const saved = (localStorage.getItem(TAB_STORAGE_KEY) || '').toLowerCase();
      if (saved === 'info' || saved === 'remote') return saved;
    } catch (_) {}
    return 'remote';
  }

  function setActiveTab(tab, triggerPoll) {
    activeTab = (tab === 'info') ? 'info' : 'remote';
    pageTitle.textContent = (activeTab === 'info') ? 'Info' : 'Remote';

    if (activeTab === 'info') {
      remoteView.classList.add('hidden');
      infoView.classList.remove('hidden');
      tabRemoteBtn.classList.remove('active');
      tabInfoBtn.classList.add('active');
      tabRemoteBtn.setAttribute('aria-selected', 'false');
      tabInfoBtn.setAttribute('aria-selected', 'true');
    } else {
      infoView.classList.add('hidden');
      remoteView.classList.remove('hidden');
      tabInfoBtn.classList.remove('active');
      tabRemoteBtn.classList.add('active');
      tabInfoBtn.setAttribute('aria-selected', 'false');
      tabRemoteBtn.setAttribute('aria-selected', 'true');
    }

    try { localStorage.setItem(TAB_STORAGE_KEY, activeTab); } catch (_) {}
    const desiredHash = '#' + activeTab;
    if (window.location.hash !== desiredHash) {
      try {
        history.replaceState(null, '', desiredHash);
      } catch (_) {
        window.location.hash = desiredHash;
      }
    }

    if (triggerPoll) {
      pollActiveTab();
    }
  }

  tabRemoteBtn.addEventListener('click', function() {
    setActiveTab('remote', true);
  });
  tabInfoBtn.addEventListener('click', function() {
    setActiveTab('info', true);
  });
  window.addEventListener('hashchange', function() {
    const hash = (window.location.hash || '').replace('#', '').toLowerCase();
    if ((hash === 'info' || hash === 'remote') && hash !== activeTab) {
      setActiveTab(hash, true);
    }
  });

  async function apiFetch(path, options) {
    const opts = Object.assign({}, options || {});
    opts.headers = Object.assign({
      'X-Key': ACCESS_KEY,
      'Content-Type': 'application/json'
    }, opts.headers || {});
    const res = await fetch(path, opts);
    if (res.status === 401 || res.status === 403 || res.status === 429) {
      let msg = 'Access denied (' + res.status + ')';
      try { const j = await res.json(); if (j && j.error) msg = j.error; } catch (_) {}
      throw new Error(msg);
    }
    if (!res.ok) {
      let msg = 'HTTP ' + res.status;
      try { const j = await res.json(); if (j && j.error) msg = j.error; } catch (_) {}
      throw new Error(msg);
    }
    return await res.json();
  }

  function showBanner(msg) {
    connBanner.textContent = msg;
    connBanner.classList.add('show');
  }

  function hideBanner() {
    connBanner.classList.remove('show');
  }

  function setCardStatus(dotId, valId, tone) {
    const dot = document.getElementById(dotId);
    const val = valId ? document.getElementById(valId) : null;
    if (dot) dot.className = 'status-dot' + (tone ? ' ' + tone : '');
    if (val) val.className = 'info-val' + (tone ? ' ' + tone : '');
  }

  function formatDuration(sec) {
    const s = Math.max(0, Math.floor(sec || 0));
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const r = s % 60;
    return String(h).padStart(2, '0') + ':' + String(m).padStart(2, '0') + ':' + String(r).padStart(2, '0');
  }

  function formatMbps(kbps) {
    if (kbps === null || kbps === undefined || isNaN(kbps)) return '--';
    return (kbps / 1000).toFixed(1);
  }

  function capitalize(str) {
    if (!str) return '--';
    return str.charAt(0).toUpperCase() + str.slice(1);
  }

  function renderState(s) {
    currentState = s;
    if (s && s.uiStyle && document.body) {
      document.body.dataset.style = s.uiStyle;
    }

    if (s.reconnecting) {
      const attemptPart = s.reconnectAttempt ? (' #' + s.reconnectAttempt) : '';
      const nextPart = (s.reconnectNextInSec && s.reconnectNextInSec > 0) ? (' (' + s.reconnectNextInSec + 's)') : '';
      liveText.textContent = 'Reconnecting' + attemptPart + nextPart;
      livePill.className = 'pill reconnecting';
      connectedPill.style.display = 'none';
    } else if (s.state === 'STALLED' || s.stalled) {
      liveText.textContent = 'STALLED';
      livePill.className = 'pill reconnecting';
      connectedPill.style.display = 'none';
    } else if (s.live) {
      liveText.textContent = 'LIVE';
      livePill.className = 'pill live';
      if (s.justReconnectedMessage) {
        connectedPill.textContent = s.justReconnectedMessage;
        connectedPill.style.display = 'inline-flex';
      } else {
        connectedPill.style.display = 'none';
      }
    } else {
      liveText.textContent = 'OFFLINE';
      livePill.className = 'pill';
      connectedPill.style.display = 'none';
    }

    if (s.canvasMode) {
      modePill.textContent = s.canvasMode;
      modePill.style.display = 'inline-flex';
    } else {
      modePill.style.display = 'none';
    }

    pausedPill.style.display = s.paused ? 'inline-flex' : 'none';
    pauseBtn.textContent = s.paused ? 'Resume' : 'Pause';
    pauseBtn.className = s.paused ? 'btn btn-pause paused' : 'btn btn-pause';

    const canReconnect = Boolean(
      s.live ||
      s.stalled ||
      s.reconnecting ||
      s.paused ||
      s.state === 'STALLED' ||
      s.state === 'PREPARING' ||
      s.state === 'CONNECTING' ||
      s.state === 'PAUSED'
    );
    reconnectBtn.disabled = !canReconnect;
    reconnectBtn.textContent = s.reconnecting ? 'Reconnecting...' : 'Reconnect';

    if (s.micMuted) {
      micMuteBtn.textContent = '🔇 Mic Muted — Tap to Unmute';
      micMuteBtn.className = 'btn mic-toggle muted';
    } else {
      micMuteBtn.textContent = '🎙️ Mic Live — Tap to Mute';
      micMuteBtn.className = 'btn mic-toggle';
    }

    if (!micDragging) {
      micVolSlider.value = s.micVolume;
      micVolLabel.textContent = s.micVolume + '%';
    }
    if (!gameDragging) {
      gameVolSlider.value = s.gameVolume;
      gameVolLabel.textContent = s.gameVolume + '%';
    }

    stopCard.style.display = s.allowRemoteStop ? 'block' : 'none';
    if (!s.allowRemoteStop) {
      stopConfirm.classList.remove('show');
    }

    sceneGrid.innerHTML = '';
    if (!s.scenes || s.scenes.length === 0) {
      const empty = document.createElement('div');
      empty.style.color = 'var(--muted)';
      empty.style.fontSize = '13px';
      empty.textContent = 'No scenes available';
      sceneGrid.appendChild(empty);
    } else {
      s.scenes.forEach(function(sc) {
        const b = document.createElement('button');
        b.type = 'button';
        b.className = 'scene-btn' + (sc.id === s.activeSceneId ? ' active' : '');
        b.textContent = sc.name;
        b.addEventListener('click', async function() {
          try {
            await apiFetch('/api/scene', { method: 'POST', body: JSON.stringify({ id: sc.id }) });
            await pollState();
          } catch (e) {
            showBanner('Connection lost: ' + e.message);
          }
        });
        sceneGrid.appendChild(b);
      });
    }
  }

  function renderInfo(d) {
    const h = d.health || {};
    const lvl = (h.level || 'excellent').toLowerCase();
    const healthTone = (lvl === 'poor') ? 'red' : ((lvl === 'fair') ? 'yellow' : 'green');
    document.getElementById('valHealth').textContent = capitalize(lvl);
    document.getElementById('subHealth').textContent = (h.reasons && h.reasons.length) ? h.reasons.join(' • ') : '--';
    setCardStatus('dotHealth', 'valHealth', d.live || d.state === 'RECONNECTING' || d.state === 'STALLED' || d.state === 'ERROR' ? healthTone : '');

    const fps = d.fps || {};
    const encFps = fps.encoded != null ? fps.encoded : 0;
    const tgtFps = fps.target != null ? fps.target : 30;
    const capFps = fps.captured != null ? fps.captured : 0;
    let fpsTone = '';
    if (d.live && tgtFps > 0) {
      const ratio = encFps / tgtFps;
      fpsTone = ratio < 0.6 ? 'red' : (ratio < 0.85 ? 'yellow' : 'green');
    }
    document.getElementById('valFps').textContent = encFps + ' / ' + tgtFps;
    document.getElementById('subFps').textContent = 'Captured: ' + capFps + ' fps';
    setCardStatus('dotFps', 'valFps', fpsTone);

    const fr = d.frames || {};
    const drops = fr.dropped != null ? fr.dropped : 0;
    const dropPct = fr.droppedPercent != null ? fr.droppedPercent : 0;
    const dropTone = dropPct > 5 ? 'red' : (dropPct >= 2 ? 'yellow' : 'green');
    document.getElementById('valDrops').textContent = drops + ' (' + Number(dropPct).toFixed(1) + '%)';
    document.getElementById('subDrops').textContent = dropPct > 5 ? 'High drop rate' : (dropPct >= 2 ? 'Elevated drops' : 'Stable frames');
    setCardStatus('dotDrops', 'valDrops', dropTone);

    const br = d.bitrate || {};
    const curKbps = br.currentKbps != null ? br.currentKbps : 0;
    const tgtKbps = br.targetKbps != null ? br.targetKbps : 0;
    let brTone = '';
    if (d.live && tgtKbps > 0) {
      brTone = (curKbps / tgtKbps) < 0.7 ? 'yellow' : 'green';
    }
    document.getElementById('valBitrate').textContent = formatMbps(curKbps) + ' / ' + formatMbps(tgtKbps) + ' Mbps';
    document.getElementById('subBitrate').textContent = curKbps + ' / ' + tgtKbps + ' kbps';
    setCardStatus('dotBitrate', 'valBitrate', brTone);

    const net = d.network || {};
    const transportMap = { wifi: 'WiFi', cellular: 'Mobile data', ethernet: 'Ethernet', none: 'Disconnected' };
    const trLabel = transportMap[net.transport] || capitalize(net.transport || 'none');
    const netTone = (net.transport === 'none') ? 'red' : ((net.sendQueueMs && net.sendQueueMs > 1500) ? 'yellow' : 'green');
    document.getElementById('valNetwork').textContent = trLabel;
    const netParts = [];
    if (net.upKbps != null) netParts.push('Up ~' + formatMbps(net.upKbps) + ' Mbps');
    if (net.rttMs != null) netParts.push('RTT ' + net.rttMs + 'ms');
    else if (net.sendQueueMs != null) netParts.push('Queue ' + net.sendQueueMs + 'ms');
    document.getElementById('subNetwork').textContent = netParts.length ? netParts.join(' • ') : 'No link stats';
    setCardStatus('dotNetwork', 'valNetwork', netTone);

    const bat = d.battery || {};
    const batPct = bat.percent;
    const batTone = (batPct != null && batPct <= 15 && !bat.charging) ? 'red' : ((batPct != null && batPct <= 25 && !bat.charging) ? 'yellow' : 'green');
    document.getElementById('valBattery').textContent = batPct != null ? (batPct + '%') : '--';
    const batState = bat.charging ? 'Charging' : 'Discharging';
    const batTemp = (bat.temperatureC != null) ? (' • ' + Number(bat.temperatureC).toFixed(1) + '°C') : '';
    document.getElementById('subBattery').textContent = batState + batTemp;
    setCardStatus('dotBattery', 'valBattery', batPct != null ? batTone : '');

    document.getElementById('valUptime').textContent = formatDuration(d.uptimeSec || 0);
    document.getElementById('subUptime').textContent = (d.state || 'IDLE') + (d.canvasMode ? (' • ' + d.canvasMode) : '');
    setCardStatus('dotUptime', 'valUptime', d.live ? 'green' : ((d.state === 'RECONNECTING' || d.state === 'STALLED') ? 'yellow' : ''));

    const rec = d.reconnects || {};
    const recCount = rec.count != null ? rec.count : 0;
    const recTone = (d.state === 'RECONNECTING' || d.state === 'STALLED') ? 'red' : (recCount > 0 ? 'yellow' : 'green');
    document.getElementById('valReconnects').textContent = String(recCount);
    const recReason = rec.lastReason ? rec.lastReason : (recCount > 0 ? 'Recovered' : 'No disconnects');
    const recDowntime = (rec.downtimeSec && rec.downtimeSec > 0) ? (' (' + rec.downtimeSec + 's down)') : '';
    document.getElementById('subReconnects').textContent = recReason + recDowntime;
    setCardStatus('dotReconnects', 'valReconnects', recTone);

    const th = (d.thermal && d.thermal.status) ? d.thermal.status.toLowerCase() : 'unknown';
    const thWarn = (d.thermal && d.thermal.warning) ? d.thermal.warning : '';
    const thTone = (th === 'hot' || th === 'critical' || thWarn) ? 'red' : (th === 'warm' ? 'yellow' : (th === 'normal' ? 'green' : ''));
    document.getElementById('valThermal').textContent = thWarn || capitalize(th);
    document.getElementById('subThermal').textContent = thWarn ? 'Throttling active' : ((th === 'critical' || th === 'hot') ? 'Throttling active' : 'Device thermals');
    setCardStatus('dotThermal', 'valThermal', thTone);

    const perfCard = document.getElementById('cardPerfLevel');
    if (d.perfLevel != null) {
      perfCard.style.display = 'flex';
      document.getElementById('valPerf').textContent = capitalize(String(d.perfLevel));
    } else {
      perfCard.style.display = 'none';
    }

    const mem = d.memory || {};
    const appMb = mem.appMb != null ? mem.appMb : '--';
    const freePct = mem.deviceFreePercent;
    const memTone = (freePct != null && freePct < 10) ? 'red' : ((freePct != null && freePct < 20) ? 'yellow' : 'green');
    document.getElementById('valMemory').textContent = appMb + ' MB';
    document.getElementById('subMemory').textContent = freePct != null ? ('Device free: ' + freePct + '%') : 'App heap used';
    setCardStatus('dotMemory', 'valMemory', freePct != null ? memTone : '');

    const aud = d.audio || {};
    const micPct = Math.round(Math.max(0, Math.min(1, aud.micLevel || 0)) * 100);
    const gamePct = Math.round(Math.max(0, Math.min(1, aud.gameLevel || 0)) * 100);
    document.getElementById('barMic').style.width = micPct + '%';
    document.getElementById('barGame').style.width = gamePct + '%';
    document.getElementById('subAudio').textContent = 'Mic ' + micPct + '% • Game ' + gamePct + '%';
  }

  async function pollState() {
    try {
      const data = await apiFetch('/api/state', { method: 'GET' });
      hideBanner();
      renderState(data);
    } catch (e) {
      const msg = (e && e.message && (e.message.includes('Unauthorized') || e.message.includes('Blocked') || e.message.includes('401')))
        ? e.message
        : 'Connection lost — retrying...';
      showBanner(msg);
    }
  }

  async function pollInfo() {
    try {
      const data = await apiFetch('/api/info', { method: 'GET' });
      hideBanner();
      renderInfo(data);
    } catch (e) {
      const msg = (e && e.message && (e.message.includes('Unauthorized') || e.message.includes('Blocked') || e.message.includes('401')))
        ? e.message
        : 'Connection lost — retrying...';
      showBanner(msg);
    }
  }

  function pollActiveTab() {
    if (activeTab === 'info') {
      return pollInfo();
    }
    return pollState();
  }

  pauseBtn.addEventListener('click', async function() {
    try {
      await apiFetch('/api/pause', { method: 'POST', body: JSON.stringify({ paused: !currentState.paused }) });
      await pollState();
    } catch (e) {
      showBanner('Connection lost: ' + e.message);
    }
  });

  reconnectBtn.addEventListener('click', async function() {
    reconnectBtn.disabled = true;
    reconnectBtn.textContent = 'Reconnecting...';
    try {
      await apiFetch('/api/reconnect', { method: 'POST', body: '{}' });
      await pollState();
    } catch (e) {
      showBanner('Reconnect failed: ' + e.message);
    } finally {
      renderState(currentState);
    }
  });

  micMuteBtn.addEventListener('click', async function() {
    try {
      await apiFetch('/api/mic', { method: 'POST', body: JSON.stringify({ muted: !currentState.micMuted }) });
      await pollState();
    } catch (e) {
      showBanner('Connection lost: ' + e.message);
    }
  });

  micVolSlider.addEventListener('pointerdown', function() { micDragging = true; });
  micVolSlider.addEventListener('touchstart', function() { micDragging = true; }, { passive: true });
  micVolSlider.addEventListener('input', function() {
    micDragging = true;
    micVolLabel.textContent = micVolSlider.value + '%';
  });
  micVolSlider.addEventListener('change', async function() {
    micDragging = false;
    const val = parseInt(micVolSlider.value, 10);
    micVolLabel.textContent = val + '%';
    try {
      await apiFetch('/api/mic-volume', { method: 'POST', body: JSON.stringify({ value: val }) });
      await pollState();
    } catch (e) {
      showBanner('Connection lost: ' + e.message);
    }
  });

  gameVolSlider.addEventListener('pointerdown', function() { gameDragging = true; });
  gameVolSlider.addEventListener('touchstart', function() { gameDragging = true; }, { passive: true });
  gameVolSlider.addEventListener('input', function() {
    gameDragging = true;
    gameVolLabel.textContent = gameVolSlider.value + '%';
  });
  gameVolSlider.addEventListener('change', async function() {
    gameDragging = false;
    const val = parseInt(gameVolSlider.value, 10);
    gameVolLabel.textContent = val + '%';
    try {
      await apiFetch('/api/game-volume', { method: 'POST', body: JSON.stringify({ value: val }) });
      await pollState();
    } catch (e) {
      showBanner('Connection lost: ' + e.message);
    }
  });

  stopBtn.addEventListener('click', function() {
    stopConfirm.classList.add('show');
  });
  stopNoBtn.addEventListener('click', function() {
    stopConfirm.classList.remove('show');
  });
  stopYesBtn.addEventListener('click', async function() {
    stopConfirm.classList.remove('show');
    try {
      await apiFetch('/api/stop', { method: 'POST', body: '{}' });
      await pollState();
    } catch (e) {
      showBanner('Connection lost: ' + e.message);
    }
  });

  setActiveTab(readInitialTab(), true);
  setInterval(pollActiveTab, 1000);
})();
</script>
</body>
</html>
""".trimIndent()
