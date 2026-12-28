// Makes the Il2CppInterop wrapper assemblies for H3VR2 on the PC, the same way BepInEx does on first launch:
// GameAssemblyPath stays null: its xref scan is x86-only and dies on this arm64 game. The attribute
// injector layer supplies field offsets (without it every struct field lands at offset 0).
//   1. Cpp2IL reads libil2cpp.so + global-metadata.dat and builds stand-in .NET assemblies
//   2. Il2CppInterop.Generator turns those into wrapper assemblies C# plugins compile and run against
// usage: InteropGen <libil2cpp.so> <global-metadata.dat> <unity version> <out dir>
using AssetRipper.Primitives;
using Cpp2IL.Core;
using Cpp2IL.Core.Api;
using Il2CppInterop.Common;
using Cpp2IL.Core.OutputFormats;
using Cpp2IL.Core.ProcessingLayers;
using Il2CppInterop.Generator;
using Il2CppInterop.Generator.Runners;
using Microsoft.Extensions.Logging;

var (bin, meta, ver, outDir) = (args[0], args[1], args[2], args[3]);
var sw = System.Diagnostics.Stopwatch.StartNew();
Console.WriteLine($"[1/2] Cpp2IL on {bin} ({ver})");
Cpp2IlApi.Init();
Cpp2IlApi.ConfigureLib(false);
Cpp2IlApi.InitializeLibCpp2Il(bin, meta, UnityVersion.Parse(ver), false);
var layers = new List<Cpp2IlProcessingLayer> { new AttributeInjectorProcessingLayer() };
foreach (var l in layers) l.PreProcess(Cpp2IlApi.CurrentAppContext, layers);
foreach (var l in layers) l.Process(Cpp2IlApi.CurrentAppContext, null);
var source = new AsmResolverDllOutputFormatDefault().BuildAssemblies(Cpp2IlApi.CurrentAppContext);
Console.WriteLine($"      {source.Count} assemblies in {sw.Elapsed.TotalSeconds:F0} s");

Console.WriteLine("[2/2] Il2CppInterop generator");
Directory.CreateDirectory(outDir);
var opts = new GeneratorOptions {
    GameAssemblyPath = null, Source = source, OutputDir = outDir,
    UnityBaseLibsDir = null, Parallel = true,
    Il2CppPrefixMode = GeneratorOptions.PrefixMode.OptOut,
};
Il2CppInteropGenerator.Create(opts).AddLogger(new ConsoleLog()).AddInteropAssemblyGenerator().Run();
Console.WriteLine($"done: {Directory.GetFiles(outDir, "*.dll").Length} assemblies in {outDir} ({sw.Elapsed.TotalSeconds:F0} s)");

class ConsoleLog : ILogger {
    public IDisposable BeginScope<T>(T s) => null;
    public bool IsEnabled(LogLevel l) => l >= LogLevel.Information;
    public void Log<T>(LogLevel l, EventId id, T s, Exception e, Func<T, Exception, string> f) {
        if (IsEnabled(l)) Console.WriteLine($"      [{l}] {f(s, e)}{(e != null ? " " + e.Message : "")}");
    }
}
