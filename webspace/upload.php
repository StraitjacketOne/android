<?php
/**
 * Cloudcap POC.
 * Aktionen: start, chunk, finish, file.
 * PCM s16le, mono, 16 kHz wird an eine WAV-Datei angehängt.
 * Nach jedem bestätigten Chunk ist der WAV-Header aktuell, die Datei ist
 * abspielbar, auch wenn finish nie ankommt.
 *
 * Strato: /www/html/schnecki_info/android/upload.php
 * Aufnahmen: /www/html/schnecki_info/android/upload/
 * Öffentlich: https://schnecki.info/android/upload.php
 */
declare(strict_types=1);

ini_set('display_errors', '0');

const SAMPLE_RATE = 16000;
const CHANNELS = 1;
const BITS = 16;
const HEADER_BYTES = 44;
const MAX_CHUNK_BYTES = 262144;
const MAX_SESSION_BYTES = 33554432;

function respond(int $code, array $payload): void
{
    if (!headers_sent()) {
        http_response_code($code);
        header('Content-Type: application/json; charset=utf-8');
    }
    echo json_encode($payload, JSON_UNESCAPED_UNICODE);
    exit;
}

function fail(int $code, string $message): void
{
    respond($code, ['ok' => false, 'error' => $message]);
}

function ok(array $payload): void
{
    respond(200, ['ok' => true] + $payload);
}

set_exception_handler(static function (Throwable $e): void {
    fail(500, 'serverfehler');
});

function cfg(): array
{
    $path = __DIR__ . '/config.php';
    if (!is_file($path)) {
        fail(500, 'config.php fehlt');
    }
    $cfg = require $path;
    if (!is_array($cfg) || !isset($cfg['token'], $cfg['upload_dir'])) {
        fail(500, 'config.php unvollständig');
    }
    $token = (string) $cfg['token'];
    $dir = rtrim((string) $cfg['upload_dir'], "/\\");
    if ($token === '' || $token === 'CHANGE_ME' || $dir === '') {
        fail(500, 'config.php unvollständig');
    }
    if (!is_dir($dir) && !mkdir($dir, 0775, true) && !is_dir($dir)) {
        fail(500, 'upload_dir nicht anlegbar');
    }
    $real = realpath($dir);
    if ($real === false) {
        fail(500, 'upload_dir nicht lesbar');
    }
    return ['token' => $token, 'upload_dir' => $real];
}

function authorize(array $cfg): void
{
    $token = '';
    if (isset($_SERVER['HTTP_X_AUTH_TOKEN'])) {
        $token = (string) $_SERVER['HTTP_X_AUTH_TOKEN'];
    } elseif (isset($_SERVER['HTTP_AUTHORIZATION'])
        && preg_match('/^Bearer\s+(\S+)$/i', (string) $_SERVER['HTTP_AUTHORIZATION'], $match)) {
        $token = $match[1];
    }
    if ($token === '' || !hash_equals($cfg['token'], $token)) {
        fail(401, 'unauthorized');
    }
}

function new_session_id(): string
{
    return bin2hex(random_bytes(16));
}

function require_session_id(): string
{
    $id = (string) ($_SERVER['HTTP_X_SESSION_ID'] ?? '');
    if (!preg_match('/^[a-f0-9]{32}$/', $id)) {
        fail(400, 'session_id fehlt oder ungültig');
    }
    return $id;
}

function paths(array $cfg, string $id): array
{
    return [
        'wav' => $cfg['upload_dir'] . DIRECTORY_SEPARATOR . $id . '.wav',
        'meta' => $cfg['upload_dir'] . DIRECTORY_SEPARATOR . $id . '.json',
    ];
}

function wav_header(int $dataBytes): string
{
    $blockAlign = CHANNELS * (int) (BITS / 8);
    $byteRate = SAMPLE_RATE * $blockAlign;
    $header = pack(
        'a4Va4a4VvvVVvva4V',
        'RIFF',
        36 + $dataBytes,
        'WAVE',
        'fmt ',
        16,
        1,
        CHANNELS,
        SAMPLE_RATE,
        $byteRate,
        $blockAlign,
        BITS,
        'data',
        $dataBytes
    );
    if (strlen($header) !== HEADER_BYTES) {
        throw new RuntimeException('WAV-Header hat ' . strlen($header) . ' Bytes');
    }
    return $header;
}

function write_meta(string $path, array $meta): void
{
    $tmp = $path . '.tmp';
    $json = json_encode($meta, JSON_UNESCAPED_UNICODE);
    if ($json === false || file_put_contents($tmp, $json, LOCK_EX) === false) {
        fail(500, 'meta schreiben fehlgeschlagen');
    }
    if (!rename($tmp, $path)) {
        @unlink($path);
        if (!rename($tmp, $path)) {
            @unlink($tmp);
            fail(500, 'meta rename fehlgeschlagen');
        }
    }
}

function read_meta(string $path): array
{
    $raw = file_get_contents($path);
    if ($raw === false) {
        fail(500, 'meta lesen fehlgeschlagen');
    }
    $meta = json_decode($raw, true);
    if (!is_array($meta)) {
        fail(500, 'meta defekt');
    }
    return $meta;
}

function open_wav(string $path, string $mode)
{
    $fh = fopen($path, $mode);
    if ($fh === false) {
        fail(500, 'datei nicht zu öffnen');
    }
    if (!flock($fh, LOCK_EX)) {
        fclose($fh);
        fail(500, 'datei gesperrt');
    }
    return $fh;
}

function close_wav($fh): void
{
    fflush($fh);
    flock($fh, LOCK_UN);
    fclose($fh);
}

function action_start(array $cfg): void
{
    $id = new_session_id();
    $file = paths($cfg, $id);
    $fh = open_wav($file['wav'], 'wb');
    try {
        if (fwrite($fh, wav_header(0)) !== HEADER_BYTES) {
            fail(500, 'header schreiben fehlgeschlagen');
        }
    } finally {
        close_wav($fh);
    }
    write_meta($file['meta'], [
        'session_id' => $id,
        'created' => gmdate('c'),
        'next_index' => 0,
        'data_bytes' => 0,
        'last_chunk_bytes' => 0,
        'complete' => false,
        'sha256' => null,
    ]);
    ok([
        'session_id' => $id,
        'sample_rate' => SAMPLE_RATE,
        'channels' => CHANNELS,
        'bits' => BITS,
    ]);
}

function action_chunk(array $cfg): void
{
    $id = require_session_id();
    $indexRaw = (string) ($_SERVER['HTTP_X_CHUNK_INDEX'] ?? '');
    if (!preg_match('/^\d{1,9}$/', $indexRaw)) {
        fail(400, 'chunk index fehlt oder ungültig');
    }
    $index = (int) $indexRaw;
    $raw = file_get_contents('php://input');
    if ($raw === false || $raw === '') {
        fail(400, 'leerer chunk');
    }
    $length = strlen($raw);
    if ($length > MAX_CHUNK_BYTES) {
        fail(413, 'chunk zu groß');
    }
    if ($length % 2 !== 0) {
        fail(400, 'chunk nicht 16-bit ausgerichtet');
    }

    $file = paths($cfg, $id);
    if (!is_file($file['wav']) || !is_file($file['meta'])) {
        fail(404, 'session unbekannt');
    }

    $fh = open_wav($file['wav'], 'r+b');
    try {
        $meta = read_meta($file['meta']);
        if (!empty($meta['complete'])) {
            fail(409, 'session bereits abgeschlossen');
        }
        $next = (int) $meta['next_index'];
        $dataBytes = (int) $meta['data_bytes'];

        if ($index === $next - 1 && $next > 0) {
            if ($length !== (int) $meta['last_chunk_bytes']) {
                fail(409, 'chunk wiederholung mit anderer größe');
            }
            ok([
                'session_id' => $id,
                'chunk_index' => $index,
                'bytes' => $length,
                'total' => $dataBytes,
                'duplicate' => true,
            ]);
        }
        if ($index !== $next) {
            fail(409, 'chunk index erwartet ' . $next);
        }
        if ($dataBytes + $length > MAX_SESSION_BYTES) {
            fail(413, 'aufnahme zu lang');
        }

        $stat = fstat($fh);
        $size = $stat === false ? -1 : (int) $stat['size'];
        if ($size !== HEADER_BYTES + $dataBytes) {
            fail(500, 'datei und meta passen nicht zusammen');
        }
        if (fseek($fh, 0, SEEK_END) !== 0 || fwrite($fh, $raw) !== $length) {
            fail(500, 'chunk schreiben fehlgeschlagen');
        }
        $dataBytes += $length;
        if (fseek($fh, 0, SEEK_SET) !== 0 || fwrite($fh, wav_header($dataBytes)) !== HEADER_BYTES) {
            fail(500, 'header aktualisieren fehlgeschlagen');
        }

        $meta['next_index'] = $next + 1;
        $meta['data_bytes'] = $dataBytes;
        $meta['last_chunk_bytes'] = $length;
        write_meta($file['meta'], $meta);
    } finally {
        close_wav($fh);
    }

    ok([
        'session_id' => $id,
        'chunk_index' => $index,
        'bytes' => $length,
        'total' => $dataBytes,
    ]);
}

function action_finish(array $cfg): void
{
    $id = require_session_id();
    $file = paths($cfg, $id);
    if (!is_file($file['wav']) || !is_file($file['meta'])) {
        fail(404, 'session unbekannt');
    }

    $fh = open_wav($file['wav'], 'r+b');
    try {
        $meta = read_meta($file['meta']);
        if (empty($meta['complete'])) {
            if (fseek($fh, 0, SEEK_SET) !== 0) {
                fail(500, 'hash seek fehlgeschlagen');
            }
            $ctx = hash_init('sha256');
            hash_update_stream($ctx, $fh);
            $meta['complete'] = true;
            $meta['sha256'] = hash_final($ctx);
            $meta['finished'] = gmdate('c');
            write_meta($file['meta'], $meta);
        }
    } finally {
        close_wav($fh);
    }

    ok([
        'session_id' => $id,
        'sha256' => $meta['sha256'],
        'bytes' => (int) $meta['data_bytes'],
        'filename' => $id . '.wav',
    ]);
}

function action_file(array $cfg): void
{
    $id = require_session_id();
    $file = paths($cfg, $id);
    if (!is_file($file['wav'])) {
        fail(404, 'session unbekannt');
    }
    $fh = fopen($file['wav'], 'rb');
    if ($fh === false || !flock($fh, LOCK_SH)) {
        if (is_resource($fh)) {
            fclose($fh);
        }
        fail(500, 'datei nicht lesbar');
    }
    clearstatcache(true, $file['wav']);
    $size = filesize($file['wav']);
    header('Content-Type: audio/wav');
    header('Content-Length: ' . $size);
    header('Cache-Control: no-store');
    fpassthru($fh);
    flock($fh, LOCK_UN);
    fclose($fh);
    exit;
}

$cfg = cfg();
authorize($cfg);

$action = (string) ($_GET['action'] ?? '');
if ($action === 'start') {
    action_start($cfg);
} elseif ($action === 'chunk') {
    action_chunk($cfg);
} elseif ($action === 'finish') {
    action_finish($cfg);
} elseif ($action === 'file') {
    action_file($cfg);
}
fail(400, 'unbekannte action');
