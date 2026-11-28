// v2 conformance program for stand-in/conformance.mjs --v2 (see spec/v2/conformance.json).
//
//   node stand-in/conformance.mjs --v2 -- dotnet sdk/dotnet/examples/ConformanceV2/bin/Release/net10.0/ConformanceV2.dll
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using Supertext.Sdk.V1;
using Supertext.Sdk.V2;
using SupertextClient = Supertext.Sdk.V2.SupertextClient;
using SupertextClientOptions = Supertext.Sdk.V2.SupertextClientOptions;
using SupertextException = Supertext.Sdk.V2.SupertextException;

Console.InputEncoding = new System.Text.UTF8Encoding(false);
Console.OutputEncoding = new System.Text.UTF8Encoding(false);

var request = JsonNode.Parse(Console.In.ReadToEnd())!.AsObject();
var segments = request["segments"]!.AsArray()
    .Select(s => new KeyValuePair<string, Segment>((string)s!["key"]!, new Segment((string)s["text"]!, (bool?)s["html"] ?? false)))
    .ToList();
var politeness = (string?)request["politeness"] switch
{
    "more" => Politeness.More,
    "less" => Politeness.Less,
    _ => Politeness.Default,
};

var client = new SupertextClient(
    Environment.GetEnvironmentVariable("SUPERTEXT_API_KEY"),
    new SupertextClientOptions
    {
        BaseUrl = Environment.GetEnvironmentVariable("SUPERTEXT_API_URL") ?? SupertextClient.LiveBaseUrl,
        PollInterval = TimeSpan.FromMilliseconds(100),
    });

JsonObject output;
try
{
    var translations = await client.TranslateTextsAsync(segments, (string)request["targetLang"]!, (string?)request["sourceLang"], politeness,
        maxCharacters: (int?)request["maxCharacters"] ?? SupertextClient.DefaultMaxTextCharacters);
    var result = new JsonObject();
    foreach (var (key, text) in translations)
    {
        result[key] = text;
    }
    output = new JsonObject { ["translations"] = result };
}
catch (SupertextException e)
{
    output = new JsonObject { ["error"] = new JsonObject { ["code"] = e.Code, ["status"] = e.Status } };
}

Console.Out.Write(output.ToJsonString(new JsonSerializerOptions { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping }));
Console.Out.WriteLine();
