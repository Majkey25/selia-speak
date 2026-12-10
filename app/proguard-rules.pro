# Native code in sherpa-onnx and LiteRT-LM reads these classes' fields and calls their methods by name.
# Neither library ships its own keep rules.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.google.ai.edge.litertlm.** { *; }

# R8 shrinks the libraries only, which is where almost all of the removed code is. App classes keep
# their names, so release stack traces stay readable without a mapping file.
-keep class cz.localvoice.app.** { *; }
