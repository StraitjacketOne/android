<?php
/**
 * Liegt auf Strato neben dem Skript: /www/html/schnecki_info/android/config.php
 * Dieselbe Zeichenkette kommt in cloudcap.properties als CLOUDCAP_TOKEN.
 * upload_dir ist der Ablageordner direkt neben dieser Datei.
 * PHP sieht auf Strato einen anderen absoluten Pfad als WinSCP, deshalb relativ.
 */
return [
    'token' => 'CHANGE_ME',
    'upload_dir' => __DIR__ . '/upload',
];
