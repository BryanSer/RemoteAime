// Emscripten reads its script location at runtime. Keep webpack's static URL
// processing for Wasm assets, and replace only its filesystem script-name value.
class BrowserScriptLocationPlugin {
    apply(compiler) {
        const { Compilation, sources } = compiler.webpack;
        compiler.hooks.thisCompilation.tap("BrowserScriptLocationPlugin", compilation => {
            compilation.hooks.processAssets.tap(
                {
                    name: "BrowserScriptLocationPlugin",
                    stage: Compilation.PROCESS_ASSETS_STAGE_OPTIMIZE_INLINE,
                },
                assets => {
                    for (const name of Object.keys(assets)) {
                        if (!/\.m?js$/.test(name)) continue;
                        const source = assets[name].source().toString();
                        const sanitized = source.replace(
                            /\b_scriptName\s*=\s*(["'])file:\/\/[^"'\r\n]+\/skiko\.mjs\1/g,
                            '_scriptName=new URL("skiko.mjs",document.baseURI).href',
                        );
                        if (source !== sanitized) {
                            compilation.updateAsset(name, new sources.RawSource(sanitized));
                        }
                    }
                },
            );
        });
    }
}

config.plugins.push(new BrowserScriptLocationPlugin());
