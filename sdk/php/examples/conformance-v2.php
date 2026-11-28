<?php

declare(strict_types=1);

/*
 * v2 conformance program for stand-in/conformance.mjs --v2 (see spec/v2/conformance.json).
 *
 *   node stand-in/conformance.mjs --v2 -- php sdk/php/examples/conformance-v2.php
 */

use Supertext\Sdk\V1\Politeness;
use Supertext\Sdk\V1\Segment;
use Supertext\Sdk\V2\Client;
use Supertext\Sdk\V2\Protocol;
use Supertext\Sdk\V2\SupertextException;

require file_exists(__DIR__ . '/../../../vendor/autoload.php') ? __DIR__ . '/../../../vendor/autoload.php' : __DIR__ . '/../autoload.php';

$input = json_decode((string) stream_get_contents(STDIN), true, 512, JSON_THROW_ON_ERROR);
if (!is_array($input) || !is_array($input['segments'] ?? null)) {
    fwrite(STDERR, "expected a JSON object with segments\n");
    exit(2);
}

$keys = [];
$segments = [];
foreach ($input['segments'] as $segment) {
    $keys[] = (string) $segment['key'];
    $segments[] = new Segment((string) $segment['text'], (bool) ($segment['html'] ?? false));
}

$client = new Client((string) getenv('SUPERTEXT_API_KEY'), baseUrl: (string) getenv('SUPERTEXT_API_URL'), pollInterval: 0.1);

try {
    $translated = $client->translateTexts(
        $segments,
        (string) $input['targetLang'],
        isset($input['sourceLang']) ? (string) $input['sourceLang'] : null,
        isset($input['politeness']) ? (string) $input['politeness'] : Politeness::DEFAULT,
        maxCharacters: isset($input['maxCharacters']) ? (int) $input['maxCharacters'] : Protocol::DEFAULT_MAX_TEXT_CHARACTERS,
    );
    $translations = new stdClass();
    foreach ($keys as $index => $key) {
        $translations->{$key} = $translated[$index];
    }
    $output = ['translations' => $translations];
} catch (SupertextException $e) {
    $output = ['error' => ['code' => $e->errorCode, 'status' => $e->status]];
}

echo json_encode($output, JSON_UNESCAPED_SLASHES | JSON_UNESCAPED_UNICODE | JSON_THROW_ON_ERROR), "\n";
