# Generates line-icon VectorDrawables (Lucide-style geometry, 24x24, round stroke) into res/drawable.
import os, sys
ICONS = {
 "ic_line_chat": ["M7.9 20A9 9 0 1 0 4 16.1L2 22Z"],
 "ic_line_folder": ["M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-0.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z"],
 "ic_line_folder_plus": ["M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-0.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z", "M12 10v6M9 13h6"],
 "ic_line_folder_move": ["M2 9V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69 0.9l0.81 1.2a2 2 0 0 0 1.67 0.9H20a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-1", "M2 13h10", "M9 16l3-3-3-3"],
 "ic_line_code": ["M16 18l6-6-6-6", "M8 6l-6 6 6 6"],
 "ic_line_tasks": ["M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M9 12l2 2 4-4"],
 "ic_line_pin": ["M12 17v5", "M9 10.76a2 2 0 0 1-1.11 1.79l-1.78 0.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-0.76a2 2 0 0 0-1.11-1.79l-1.78-0.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z"],
 "ic_line_edit": ["M21.17 6.81a1 1 0 0 0-3.99-3.99L3.84 16.17a2 2 0 0 0-0.5 0.83l-1.32 4.35a0.5 0.5 0 0 0 0.62 0.62l4.35-1.32a2 2 0 0 0 0.83-0.5z", "M15 5l4 4"],
 "ic_line_share": ["M4 12v8a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8", "M16 6l-4-4-4 4", "M12 2v13"],
 "ic_line_trash": ["M3 6h18", "M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6", "M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2", "M10 11v6", "M14 11v6"],
 "ic_line_copy": ["M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z", "M4 16c-1.1 0-2-0.9-2-2V4c0-1.1 0.9-2 2-2h10c1.1 0 2 0.9 2 2"],
 "ic_line_regenerate": ["M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8", "M3 3v5h5"],
 "ic_line_mic": ["M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z", "M19 10v2a7 7 0 0 1-14 0v-2", "M12 19v3"],
 "ic_line_new_chat": ["M12 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7", "M18.38 2.63a1 1 0 0 1 3 3l-9.02 9.01a2 2 0 0 1-0.85 0.51l-2.87 0.84a0.5 0.5 0 0 1-0.62-0.62l0.84-2.87a2 2 0 0 1 0.51-0.85z"],
 "ic_line_settings": ["M12.22 2h-0.44a2 2 0 0 0-2 2v0.18a2 2 0 0 1-1 1.73l-0.43 0.25a2 2 0 0 1-2 0l-0.15-0.08a2 2 0 0 0-2.73 0.73l-0.22 0.38a2 2 0 0 0 0.73 2.73l0.15 0.1a2 2 0 0 1 1 1.72v0.51a2 2 0 0 1-1 1.74l-0.15 0.09a2 2 0 0 0-0.73 2.73l0.22 0.38a2 2 0 0 0 2.73 0.73l0.15-0.08a2 2 0 0 1 2 0l0.43 0.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h0.44a2 2 0 0 0 2-2v-0.18a2 2 0 0 1 1-1.73l0.43-0.25a2 2 0 0 1 2 0l0.15 0.08a2 2 0 0 0 2.73-0.73l0.22-0.39a2 2 0 0 0-0.73-2.73l-0.15-0.08a2 2 0 0 1-1-1.74v-0.5a2 2 0 0 1 1-1.74l0.15-0.09a2 2 0 0 0 0.73-2.73l-0.22-0.38a2 2 0 0 0-2.73-0.73l-0.15 0.08a2 2 0 0 1-2 0l-0.43-0.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z", "M15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0z"],
 "ic_line_search": ["M19 11a8 8 0 1 1-16 0 8 8 0 1 1 16 0z", "M21 21l-4.3-4.3"],
 "ic_line_menu": ["M4 6h16", "M4 12h16", "M4 18h10"],
 "ic_line_plus": ["M5 12h14", "M12 5v14"],
 "ic_line_close": ["M18 6L6 18", "M6 6l12 12"],
 "ic_line_check": ["M20 6L9 17l-5-5"],
 "ic_line_select": ["M3 17l2 2 4-4", "M3 7l2 2 4-4", "M13 6h8", "M13 12h8", "M13 18h8"],
 "ic_line_arrow_up": ["M12 19V5", "M5 12l7-7 7 7"],
 "ic_line_translate": ["M5 8l6 6", "M4 14l6-6 2-3", "M2 5h12", "M7 2h1", "M22 22l-5-10-5 10", "M14 18h6"],
 "ic_line_plan": ["M3 12h0.01", "M3 18h0.01", "M3 6h0.01", "M8 12h13", "M8 18h13", "M8 6h13"],
 "ic_line_user": ["M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2", "M16 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0z"],
 "ic_line_globe": ["M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0z", "M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20", "M2 12h20"],
 "ic_line_sun": ["M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0z", "M12 2v2", "M12 20v2", "M4.93 4.93l1.41 1.41", "M17.66 17.66l1.41 1.41", "M2 12h2", "M20 12h2", "M6.34 17.66l-1.41 1.41", "M19.07 4.93l-1.41 1.41"],
 "ic_line_type": ["M4 7V4h16v3", "M9 20h6", "M12 4v16"],
 "ic_line_shield": ["M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-0.67-0.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z"],
 "ic_line_info": ["M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0z", "M12 16v-4", "M12 8h0.01"],
 "ic_line_plug": ["M12 22v-5", "M9 8V2", "M15 8V2", "M18 8v5a4 4 0 0 1-4 4h-4a4 4 0 0 1-4-4V8Z"],
 "ic_line_terminal": ["M4 17l6-6-6-6", "M12 19h8"],
 "ic_line_zap": ["M4 14a1 1 0 0 1-0.78-1.63l9.9-10.2a0.5 0.5 0 0 1 0.86 0.46l-1.92 6.02A1 1 0 0 0 13 10h7a1 1 0 0 1 0.78 1.63l-9.9 10.2a0.5 0.5 0 0 1-0.86-0.46l1.92-6.02A1 1 0 0 0 11 14z"],
 "ic_line_bookmark": ["M19 21l-7-4-7 4V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v16z"],
 "ic_line_lock": ["M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z", "M7 11V7a5 5 0 0 1 10 0v4"],
 "ic_line_sliders": ["M4 21v-7", "M4 10V3", "M12 21v-9", "M12 8V3", "M20 21v-5", "M20 12V3", "M2 14h4", "M10 8h4", "M18 16h4"],
 "ic_line_alert": ["M21.73 18l-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3", "M12 9v4", "M12 17h0.01"],
 "ic_line_sparkles": ["M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9z", "M19 15l0.8 2.2L22 18l-2.2 0.8L19 21l-0.8-2.2L16 18l2.2-0.8z"],
 "ic_line_image": ["M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M11 9a2 2 0 1 1-4 0 2 2 0 1 1 4 0z", "M21 15l-3.09-3.09a2 2 0 0 0-2.82 0L6 21"],
 "ic_line_file": ["M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z", "M14 2v4a2 2 0 0 0 2 2h4"],
 "ic_line_at": ["M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0z", "M16 8v5a3 3 0 0 0 6 0v-1a10 10 0 1 0-4 8"],
 "ic_line_key": ["M2.59 18.41A2 2 0 0 0 2 19.83V21a1 1 0 0 0 1 1h3a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h1a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h0.17a2 2 0 0 0 1.42-0.59l0.81-0.81a6.5 6.5 0 1 0-4.24-4.24z", "M17 7.5a0.5 0.5 0 1 1-1 0 0.5 0.5 0 1 1 1 0z"],
 "ic_line_camera": ["M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3l-2.5-3z", "M15 13a3 3 0 1 1-6 0 3 3 0 1 1 6 0z"],
 "ic_line_file_text": ["M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z", "M14 2v4a2 2 0 0 0 2 2h4", "M10 9H8", "M16 13H8", "M16 17H8"],
 "ic_line_file_code": ["M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z", "M14 2v4a2 2 0 0 0 2 2h4", "M10 12.5L8 15l2 2.5", "M14 12.5l2 2.5-2 2.5"],
 "ic_line_file_archive": ["M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z", "M14 2v4a2 2 0 0 0 2 2h4", "M10 6h1", "M10 10h1", "M10 14h1", "M9 18h3"],
 "ic_line_file_media": ["M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z", "M14 2v4a2 2 0 0 0 2 2h4", "M10 11v6l5-3z"],
 "ic_line_stop": ["M7 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z"],
 "ic_line_git_pr": ["M21 18a3 3 0 1 1-6 0 3 3 0 1 1 6 0z", "M9 6a3 3 0 1 1-6 0 3 3 0 1 1 6 0z", "M13 6h3a2 2 0 0 1 2 2v7", "M6 9v12"],
 "ic_line_clock": ["M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0z", "M12 6v6l4 2"],
}
# icons whose geometry is directional and should mirror in RTL
MIRROR = {"ic_line_folder_move", "ic_line_regenerate"}
out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "drawable")
for name, paths in ICONS.items():
    body = "\n".join(f'    <path android:pathData="{p}" android:strokeColor="#FFFFFFFF" android:strokeWidth="1.8" android:strokeLineCap="round" android:strokeLineJoin="round" android:fillColor="#00000000"/>' for p in paths)
    mir = ' android:autoMirrored="true"' if name in MIRROR else ''
    with open(os.path.join(out, name + ".xml"), "w") as f:
        f.write(f'<?xml version="1.0" encoding="utf-8"?>\n<!-- Line icon (Lucide-style geometry, ISC). Generated by tools/gen_icons.py -->\n<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24"{mir}>\n{body}\n</vector>\n')
print(len(ICONS), "icons")
