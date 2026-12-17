"""Borra los chats de práctica de la cuenta robot (para que no llene sus 5 MB)."""
import json, os
import firebase_admin
from firebase_admin import credentials, firestore, auth
sa, email = os.environ.get("FIREBASE_SA"), os.environ.get("ROBOT_EMAIL")
if not sa or not email: raise SystemExit("Faltan FIREBASE_SA o ROBOT_EMAIL")
firebase_admin.initialize_app(credentials.Certificate(json.loads(sa)))
db = firestore.client(); uid = auth.get_user_by_email(email).uid
borrados = 0
for chat in db.collection("usuarios").document(uid).collection("chats").stream():
    for m in chat.reference.collection("mensajes").stream(): m.reference.delete(); borrados += 1
    chat.reference.delete()
db.collection("usuarios").document(uid).collection("perfil").document("datos").set({"bytes": 0, "apodo": "Robot de práctica"}, merge=True)
print(f"Chats de práctica borrados ({borrados} mensajes)")
