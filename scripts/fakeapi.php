<?php
// Faux serveur de test (émulateur) : quelques photos, tags et dossiers, sans base de données.
$p = parse_url($_SERVER['REQUEST_URI'], PHP_URL_PATH);
// Fichiers de test (analyse des visages) : servis tels quels
if ($p !== '/' && is_file(__DIR__ . '/testsite' . $p)) return false;
if ($p === '/analyze') { header('Content-Type: text/html; charset=utf-8'); readfile(__DIR__ . '/testsite/analyze.html'); exit; }
if ($p === '/ajax/faces/refs') { header('Content-Type: application/json'); readfile(__DIR__ . '/testsite/refs.json'); exit; }
function out($a) { header('Content-Type: application/json'); echo json_encode($a, JSON_UNESCAPED_UNICODE); exit; }
function png($id) {
    $w = 160; $h = 160;
    $hue = ($id * 47) % 360; $c = (1 - abs(fmod($hue / 60, 2) - 1));
    [$r, $g, $b] = [[1, $c, 0], [$c, 1, 0], [0, 1, $c], [0, $c, 1], [$c, 0, 1], [1, 0, $c]][intdiv($hue, 60) % 6];
    $raw = '';
    for ($y = 0; $y < $h; $y++) {
        $raw .= "\0";
        $k = 0.55 + 0.45 * $y / $h;
        $raw .= str_repeat(chr((int)(255 * $r * $k)) . chr((int)(255 * $g * $k)) . chr((int)(255 * $b * $k)), $w);
    }
    $chunk = fn($t, $d) => pack('N', strlen($d)) . $t . $d . pack('N', crc32($t . $d));
    header('Content-Type: image/png');
    echo "\x89PNG\r\n\x1a\n" . $chunk('IHDR', pack('NNCCCCC', $w, $h, 8, 2, 0, 0, 0)) . $chunk('IDAT', gzcompress($raw)) . $chunk('IEND', '');
    exit;
}
$ids = range(1, 40);
$tagOf = ['1' => fn($i) => $i % 2 == 1, '2' => fn($i) => $i % 3 == 0, '3' => fn($i) => $i > 30, '4' => fn($i) => false];
$folderOf = ['1' => fn($i) => $i < 10, '2' => fn($i) => $i >= 20 && $i < 26];
if (preg_match('#^/api/media/(\d+)/(thumb|preview)$#', $p, $m)) png((int)$m[1]);
if (preg_match('#^/api/media/(\d+)/info$#', $p, $m)) out(['id' => (int)$m[1], 'kind' => 'photo', 'taken_at' => '2026-11-0' . ($m[1] % 9 + 1) . ' 12:00:00', 'tags' => [], 'folders' => [], 'name' => 'IMG_' . $m[1] . '.jpg', 'size' => 123456]);
switch ($p) {
    case '/api/webcode': out(['ok' => true, 'url' => 'http://10.0.2.2:8111/analyze']);
    case '/api/media/bulk': out(['ok' => true, 'count' => count(json_decode(file_get_contents('php://input'), true)['ids'] ?? [])]);
    case '/api/stats': out(['month' => 12, 'total' => 40]);
    case '/api/meta': out(['folders' => [['id' => 1, 'name' => 'Vacances à la mer'], ['id' => 2, 'name' => 'Noël 2026']],
        'tags' => [['id' => 1, 'name' => 'Jeanne', 'kind' => 'person', 'color' => '#E0559B'], ['id' => 2, 'name' => 'Louise', 'kind' => 'person', 'color' => '#3ABBC8'],
            ['id' => 4, 'name' => 'Suzon', 'kind' => 'person', 'color' => '#8A6CF0'], ['id' => 3, 'name' => 'Anniversaire', 'kind' => 'other', 'color' => '#2F7D5B']]]);
    case '/api/albums':
        $cnt = fn($f) => count(array_filter($ids, $f));
        $last = fn($f) => ($a = array_filter($ids, $f)) ? max($a) : null;
        out(['folders' => [['id' => 1, 'name' => 'Vacances à la mer', 'kind' => 'folder', 'color' => '', 'n' => $cnt($folderOf['1']), 'cover' => $last($folderOf['1'])],
                           ['id' => 2, 'name' => 'Noël 2026', 'kind' => 'folder', 'color' => '', 'n' => $cnt($folderOf['2']), 'cover' => $last($folderOf['2'])],
                           ['id' => 3, 'name' => 'Dossier vide', 'kind' => 'folder', 'color' => '', 'n' => 0, 'cover' => null]],
             'tags' => [['id' => 3, 'name' => 'Anniversaire', 'kind' => 'other', 'color' => '#2F7D5B', 'n' => $cnt($tagOf['3']), 'cover' => $last($tagOf['3'])],
                        ['id' => 1, 'name' => 'Jeanne', 'kind' => 'person', 'color' => '#E0559B', 'n' => $cnt($tagOf['1']), 'cover' => $last($tagOf['1'])],
                        ['id' => 2, 'name' => 'Louise', 'kind' => 'person', 'color' => '#3ABBC8', 'n' => $cnt($tagOf['2']), 'cover' => $last($tagOf['2'])],
                        ['id' => 4, 'name' => 'Suzon', 'kind' => 'person', 'color' => '#8A6CF0', 'n' => 0, 'cover' => null]],
             'untagged' => ['n' => 12, 'cover' => 17]]);
    case '/api/media':
        $sel = $ids;
        if (!empty($_GET['tags'])) $sel = array_filter($sel, $tagOf[$_GET['tags']] ?? fn() => false);
        if (!empty($_GET['folder'])) $sel = array_filter($sel, $folderOf[$_GET['folder']] ?? fn() => false);
        $sel = array_reverse(array_values($sel));
        out(['items' => array_map(fn($i) => ['id' => $i, 'kind' => $i % 7 == 0 ? 'video' : 'photo', 'taken_at' => '2026-11-' . sprintf('%02d', $i % 28 + 1) . ' 12:00:00',
            'uploaded_at' => '2026-12-01 10:00:00', 'duration' => $i % 7 == 0 ? 42000 : null], $sel), 'total' => count($sel), 'page' => 1, 'has_more' => false]);
    case '/api/timeline': out(['years' => [['y' => 2026, 'n' => 40, 'months' => [['m' => 11, 'name' => 'novembre', 'n' => 40]]]]]);
    case '/api/places': out(['places' => []]);
}
http_response_code(404); out(['error' => 'Route inconnue.']);
