Put counter.tflite and model_meta.json here, bump versionCode in app/build.gradle.kts, and rebuild.
Without counter.tflite the app runs in no-model mode (counts are entered by hand).
Example model_meta.json:
{"version":"v0.1","input_size":640,"class_names":["tablet","capsule","box"],"conf_threshold":0.40,"iou_threshold":0.5}

Strip model (ml/train_strips_colab.ipynb): class_names are medicine labels (e.g. "alcet_5") plus "pocket".
model_meta.json may add "group_a" (labels whose pockets are counted) and "medicines": {"label": "Brand|strength|FORM"}
for labels the app does not know yet (built-in list: ai/group/StripResolver.kt, StripLabels.BUILT_IN).
In a debug build, Settings can load a new counter.tflite + model_meta.json without rebuilding.
