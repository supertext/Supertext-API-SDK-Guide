<?php

declare(strict_types=1);

namespace Supertext\Sdk\Tests;

use PHPUnit\Framework\Attributes\DataProvider;
use PHPUnit\Framework\TestCase;
use Supertext\Sdk\Http\HttpRequest;
use Supertext\Sdk\Http\HttpResponse;
use Supertext\Sdk\V1\Segment;
use Supertext\Sdk\V2\Client;
use Supertext\Sdk\V2\DetectedLanguage;
use Supertext\Sdk\V2\FeatureSupport;
use Supertext\Sdk\V2\Protocol;
use Supertext\Sdk\V2\SupertextException;
use Supertext\Sdk\V2\Webhooks;

/** API v2: the shared vectors in spec/v2/ and the client against a scripted transport. */
final class V2Test extends TestCase
{
    private const BASE = 'https://api-platform.supertext.com/v1/';

    /** @return array<string, mixed> */
    private static function spec(string $name): array
    {
        $json = file_get_contents(__DIR__ . '/../../../spec/v2/' . $name);
        self::assertIsString($json);
        $data = json_decode($json, true, 512, JSON_THROW_ON_ERROR);
        self::assertIsArray($data);

        return $data;
    }

    /** @return iterable<string, array{array<string, mixed>}> */
    private static function cases(string $file, string $key, string $label): iterable
    {
        foreach (self::spec($file)[$key] as $i => $case) {
            yield $i . ' ' . substr(json_encode($case[$label], JSON_THROW_ON_ERROR), 0, 50) => [$case];
        }
    }

    private static function codeOf(callable $fn): string
    {
        try {
            $fn();
        } catch (SupertextException $e) {
            return $e->errorCode;
        }
        self::fail('expected a SupertextException');
    }

    /** @return iterable<string, array{array<string, mixed>}> */
    public static function authCases(): iterable
    {
        return self::cases('auth-header.json', 'cases', 'apiKey');
    }

    /** @param array<string, mixed> $c */
    #[DataProvider('authCases')]
    public function testAuthHeader(array $c): void
    {
        if (isset($c['error'])) {
            self::assertSame($c['error'], self::codeOf(static fn () => Protocol::authHeader($c['apiKey'])));
        } else {
            self::assertSame($c['header'], Protocol::authHeader($c['apiKey']));
        }
    }

    /** @return iterable<string, array{array<string, mixed>}> */
    public static function errorCases(): iterable
    {
        return self::cases('errors.json', 'http', 'body');
    }

    /** @param array<string, mixed> $c */
    #[DataProvider('errorCases')]
    public function testErrors(array $c): void
    {
        $e = SupertextException::forResponse($c['status'], $c['body']);
        self::assertSame([$c['code'], $c['status'], $c['apiErrorCode'], $c['errorId'], $c['reason'], $c['detail']], [$e->errorCode, $e->status, $e->apiErrorCode, $e->errorId, $e->reason, $e->detail]);
    }

    /** @return iterable<string, array{array<string, mixed>}> */
    public static function statusCases(): iterable
    {
        return self::cases('errors.json', 'fileStatus', 'status');
    }

    /** @param array<string, mixed> $c */
    #[DataProvider('statusCases')]
    public function testStatusValues(array $c): void
    {
        $e = SupertextException::forStatusValue($c['kind'], $c['status'], $c['error']);
        self::assertSame([$c['code'], $c['detail']], [$e?->errorCode, $e?->detail]);
    }

    /** @return iterable<string, array{array<string, mixed>}> */
    public static function batchingCases(): iterable
    {
        return self::cases('batching.json', 'cases', 'name');
    }

    /** @param array<string, mixed> $c */
    #[DataProvider('batchingCases')]
    public function testBatching(array $c): void
    {
        $segments = [];
        foreach ($c['segments'] as $s) {
            $segments[$s['key']] = new Segment($s['text'], $s['html']);
        }
        $plan = array_map(static fn ($r) => ['kind' => $r[0], 'keys' => $r[1]], Protocol::planRequests($segments, $c['maxCharacters']));
        self::assertSame($c['batches'], $plan);
        self::assertSame(self::spec('batching.json')['defaultMaxCharacters'], Protocol::DEFAULT_MAX_TEXT_CHARACTERS);
    }

    /** @return iterable<string, array{array<string, mixed>}> */
    public static function webhookCases(): iterable
    {
        return self::cases('webhooks.json', 'cases', 'name');
    }

    /** @param array<string, mixed> $c */
    #[DataProvider('webhookCases')]
    public function testWebhooks(array $c): void
    {
        if (isset($c['error'])) {
            self::assertSame($c['error'], self::codeOf(static fn () => Webhooks::verify($c['secret'], $c['headers'], $c['body'], $c['now'])));
        } else {
            $e = Webhooks::verify($c['secret'], $c['headers'], $c['body'], $c['now']);
            self::assertSame($c['event'], ['id' => $e->id, 'type' => $e->type, 'timestamp' => $e->timestamp, 'data' => $e->data]);
        }
    }

    public function testKeyCheck(): void
    {
        $s = self::spec('api-key-check.json');
        foreach ($s['fingerprint'] as $c) {
            self::assertSame($c['fingerprint'], Protocol::apiKeyFingerprint($c['apiKey']));
        }
        foreach ($s['apiKeyCheck'] as $c) {
            $answer = $c['answer'];
            $fake = FakeTransport::queue([isset($answer['transportError']) ? new \RuntimeException('down') : new HttpResponse($answer['status'], $answer['body'])]);
            $check = (new Client('st_live_abc123', transport: $fake, now: static fn () => 1793491200.0))->checkApiKey();
            self::assertSame([$c['status'], $c['httpStatus'], $c['errorCode']], [$check->status, $check->httpStatus, $check->errorCode]);
            self::assertSame(Protocol::apiKeyFingerprint('st_live_abc123'), $check->fingerprint);
            self::assertSame(['GET account'], $fake->calls(self::BASE));
        }
    }

    private static function js(mixed $value, int $status = 200, array $headers = []): HttpResponse
    {
        return new HttpResponse($status, json_encode($value, JSON_THROW_ON_ERROR), $headers);
    }

    /** @return array<string, mixed> */
    private static function body(HttpRequest $r): array
    {
        $data = json_decode((string) $r->body, true, 512, JSON_THROW_ON_ERROR);
        self::assertIsArray($data);

        return $data;
    }

    public function testTranslateText(): void
    {
        $fake = FakeTransport::queue([self::js(['request_id' => 'r1', 'detected_source_lang' => 'en', 'translated_text' => ['Hallo'], 'enforced_terms' => ['shop' => 'Laden']])]);
        $out = (new Client(' Bearer st_live_k ', transport: $fake))->translateText(['Hello'], 'de-CH', 'en', 'more', ['shop' => 'Laden'], 'html');
        self::assertSame([['Hallo'], 'en', ['shop' => 'Laden'], 'r1'], [$out->translations, $out->detectedSourceLang, $out->enforcedTerms, $out->requestId]);
        self::assertSame('Bearer st_live_k', $fake->requests[0]->headers['Authorization']);
        self::assertSame(['text' => ['Hello'], 'target_lang' => 'de-CH', 'source_lang' => 'en', 'politeness' => 'more', 'glossary' => ['shop' => 'Laden'], 'tag_handling' => 'html'], self::body($fake->requests[0]));
        self::assertSame('incomplete_response', self::codeOf(static fn () => (new Client('k', transport: FakeTransport::queue([self::js(['translated_text' => ['x']])])))->translateText(['a', 'b'], 'de-CH')));
    }

    public function testRetryThenProblemAndNoKey(): void
    {
        $waits = [];
        $fake = FakeTransport::queue([self::js(['code' => 'rate_limited'], 429, ['Retry-After' => '2']), self::js(['code' => 'payment_required', 'detail' => 'Top up.', 'error_id' => 'e1', 'reason' => 'insufficient_credit'], 402)]);
        try {
            (new Client('k', transport: $fake, sleep: static function (float $s) use (&$waits): void {
                $waits[] = $s;
            }))->translateText(['a'], 'de-CH');
            self::fail('expected an exception');
        } catch (SupertextException $e) {
            self::assertSame(['insufficient_credit', 'insufficient_credit', 'e1', 'Top up.'], [$e->errorCode, $e->reason, $e->errorId, $e->detail]);
        }
        self::assertSame([2.0], $waits);

        try {
            (new Client('st_live_secret123', transport: FakeTransport::queue([new HttpResponse(401, 'bad key st_live_secret123')])))->getAccount();
            self::fail('expected an exception');
        } catch (SupertextException $e) {
            self::assertStringNotContainsString('st_live_secret123', $e->getMessage());
            self::assertSame('bad key ***', $e->detail);
        }
    }

    public function testTranslateTexts(): void
    {
        $fake = FakeTransport::queue([
            new HttpResponse(200, '{"translated_text":["T:one"]}'),
            new HttpResponse(200, '{"translated_text":["H:<b>two</b>"]}'),
            self::js(['file_id' => 'f1'], 202),
            self::js(['status' => 'done']),
            new HttpResponse(200, "<div data-st-id=\"0\">LONG</div>\n", ['Content-Disposition' => 'attachment; filename="c.html"']),
            self::js(['status' => 'deleted']),
        ]);
        $out = (new Client('k', transport: $fake, sleep: static fn (float $s) => null))->translateTexts(['a' => 'one', 'b' => Segment::html('<b>two</b>'), 'c' => ' ', 'd' => 'long text here'], 'de-CH', maxCharacters: 10);
        self::assertSame(['a' => 'T:one', 'b' => 'H:<b>two</b>', 'c' => ' ', 'd' => 'LONG'], $out);
        self::assertSame(['POST translate/ai/text', 'POST translate/ai/text', 'POST translate/ai/file', 'GET translate/ai/file/f1/status', 'GET translate/ai/file/f1/translation', 'DELETE translate/ai/file/f1'], $fake->calls(self::BASE));
        self::assertArrayNotHasKey('tag_handling', self::body($fake->requests[0]));
        self::assertSame('html', self::body($fake->requests[1])['tag_handling']);
        self::assertStringContainsString("Content-Type: text/html\r\n", (string) $fake->requests[2]->body);
    }

    public function testFailedFileDeletes(): void
    {
        $fake = FakeTransport::queue([self::js(['file_id' => 'f1'], 202), self::js(['status' => 'translating']), self::js(['status' => 'error', 'error' => 'Corrupt.']), self::js([])]);
        try {
            (new Client('k', transport: $fake, sleep: static fn (float $s) => null))->translateFile("\x01\x02", 'a.docx', 'fr-CH', glossary: ['a' => 'b'], useOcr: false);
            self::fail('expected an exception');
        } catch (SupertextException $e) {
            self::assertSame(['translation_error', 'Corrupt.'], [$e->errorCode, $e->detail]);
        }
        self::assertSame('DELETE', $fake->requests[3]->method);
        $upload = (string) $fake->requests[0]->body;
        self::assertStringContainsString('wordprocessingml.document', $upload);
        self::assertStringContainsString("name=\"glossary\"\r\n\r\n{\"a\":\"b\"}", $upload);
        self::assertStringContainsString("name=\"use_ocr\"\r\n\r\nfalse", $upload);
    }

    public function testNotReadyFusedAndExtras(): void
    {
        $fake = FakeTransport::queue([
            self::js(['status' => 'in_progress'], 202),
            self::js(['status' => 'in_progress'], 202),
            self::js(['translated_text' => 'Geprüft']),
            self::js(['translation_id' => 'u-1', 'briefing_applied' => true, 'service_label' => 'Optimisation', 'request_id' => 'r'], 202),
            self::js(['supported_features' => [['source_lang' => 'en', 'target_lang' => 'de-CH', 'features' => ['supports_politeness']], ['bad' => 1]]]),
            self::js(['detected_languages' => [['lang_code' => 'en', 'confidence' => 0.9, 'supports_translation' => true]]]),
            self::js(['character_count' => 5, 'prices' => ['chf' => 0.0001, 'bad' => 'x']]),
        ]);
        $c = new Client('k', transport: $fake);
        self::assertNull($c->downloadFile('x'));
        self::assertNull($c->getFusedText('t'));
        self::assertSame('Geprüft', $c->getFusedText('t'));
        $order = $c->orderFusedText('Hello', 'en', 'de-CH', briefing: 'Friendly', idempotencyKey: 'idem-1');
        self::assertSame(['u-1', true, 'Optimisation'], [$order->translationId, $order->briefingApplied, $order->serviceLabel]);
        self::assertSame('idem-1', $fake->requests[3]->headers['Idempotency-Key']);
        self::assertSame(['text' => 'Hello', 'source_lang' => 'en', 'target_lang' => 'de-CH', 'briefing' => 'Friendly'], self::body($fake->requests[3]));
        self::assertEquals([new FeatureSupport('en', 'de-CH', ['supports_politeness'])], $c->getFeatures('en', 'de-CH'));
        self::assertSame(self::BASE . 'features?source_lang=en&target_lang=de-CH', $fake->requests[4]->url);
        self::assertEquals([new DetectedLanguage('en', 0.9, true)], $c->detectLanguage('Hello'));
        $q = $c->quoteText(['Hello'], 'de-CH');
        self::assertSame([5, ['chf' => 0.0001]], [$q->characterCount, $q->prices]);
    }

    public function testWebhookCrud(): void
    {
        $hook = ['id' => 'h1', 'url' => 'https://cms.example/hook', 'event_types' => ['translation.ai_file.completed'], 'description' => null, 'status' => 'active', 'disabled_reason' => null, 'created_at' => '2026', 'last_delivery_at' => null, 'last_failure_at' => null, 'last_failure_reason' => null, 'consecutive_failures' => 0];
        $fake = FakeTransport::queue([self::js($hook + ['secret' => 'whsec_abc'], 201), self::js(['items' => [$hook]]), self::js($hook), new HttpResponse(204), self::js(['delivered' => true, 'status_code' => 200, 'error' => null, 'duration_ms' => 42])]);
        $c = new Client('k', transport: $fake);
        self::assertSame('whsec_abc', $c->createWebhook($hook['url'], $hook['event_types'])->secret);
        self::assertSame(['url' => $hook['url'], 'event_types' => $hook['event_types']], self::body($fake->requests[0]));
        self::assertCount(1, $c->listWebhooks());
        $c->updateWebhook('h1', enabled: true, clearDescription: true);
        self::assertSame(['description' => null, 'enabled' => true], self::body($fake->requests[2]));
        self::assertSame('PATCH', $fake->requests[2]->method);
        $c->deleteWebhook('h1');
        $t = $c->testWebhook('h1');
        self::assertSame([true, 200, null, 42], [$t->delivered, $t->statusCode, $t->error, $t->durationMs]);
    }

    public function testNothingSent(): void
    {
        $never = FakeTransport::queue([]);
        self::assertSame('unsupported_language', self::codeOf(static fn () => (new Client('k', transport: $never))->translateTexts(['a' => 'x'], ' ')));
        self::assertSame('missing_api_key', self::codeOf(static fn () => (new Client(' ', transport: $never))->getAccount()));
        self::assertSame([], $never->requests);
    }

    public function testFilenameFrom(): void
    {
        self::assertSame('a b.docx', Protocol::filenameFrom('attachment; filename="a b.docx"'));
        self::assertSame('Zürich.docx', Protocol::filenameFrom("attachment; filename=x.pdf; filename*=UTF-8''Z%C3%BCrich.docx"));
        self::assertNull(Protocol::filenameFrom(null));
    }
}
