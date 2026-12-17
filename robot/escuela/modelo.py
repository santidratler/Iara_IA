"""IaraGPT: el cerebro propio de Iara. Un GPT chiquito, creado desde cero (sin modelos de otros)."""
import math, torch, torch.nn as nn, torch.nn.functional as F

class Bloque(nn.Module):
    def __init__(s, d, h, contexto, drop):
        super().__init__()
        s.ln1, s.ln2 = nn.LayerNorm(d), nn.LayerNorm(d)
        s.qkv, s.proy = nn.Linear(d, 3 * d), nn.Linear(d, d)
        s.mlp = nn.Sequential(nn.Linear(d, 4 * d), nn.GELU(), nn.Linear(4 * d, d), nn.Dropout(drop))
        s.h, s.drop = h, drop
    def forward(s, x):
        B, T, C = x.shape
        q, k, v = s.qkv(s.ln1(x)).split(C, dim=2)
        q, k, v = (t.view(B, T, s.h, C // s.h).transpose(1, 2) for t in (q, k, v))
        a = F.scaled_dot_product_attention(q, k, v, is_causal=True, dropout_p=s.drop if s.training else 0)
        x = x + s.proy(a.transpose(1, 2).reshape(B, T, C))
        return x + s.mlp(s.ln2(x))

class IaraGPT(nn.Module):
    def __init__(s, vocab=8000, d=224, capas=5, cabezas=4, contexto=128, drop=0.1):
        super().__init__()
        s.cfg = dict(vocab=vocab, d=d, capas=capas, cabezas=cabezas, contexto=contexto, drop=drop)
        s.tok, s.pos = nn.Embedding(vocab, d), nn.Embedding(contexto, d)
        s.bloques = nn.ModuleList([Bloque(d, cabezas, contexto, drop) for _ in range(capas)])
        s.ln = nn.LayerNorm(d)
        s.salida = nn.Linear(d, vocab, bias=False)
        s.salida.weight = s.tok.weight          # comparte pesos: más chico y aprende más rápido
        s.apply(s._iniciar)
    def _iniciar(s, m):
        if isinstance(m, nn.Linear): nn.init.normal_(m.weight, 0, 0.02); m.bias is not None and nn.init.zeros_(m.bias)
        elif isinstance(m, nn.Embedding): nn.init.normal_(m.weight, 0, 0.02)
    def forward(s, idx, objetivo=None):
        T = idx.shape[1]
        x = s.tok(idx) + s.pos(torch.arange(T, device=idx.device))
        for b in s.bloques: x = b(x)
        logits = s.salida(s.ln(x))
        perdida = None if objetivo is None else F.cross_entropy(logits.reshape(-1, logits.size(-1)), objetivo.reshape(-1), ignore_index=-1)
        return logits, perdida
    def parametros(s): return sum(p.numel() for p in s.parameters())
    @torch.no_grad()
    def escribir(s, idx, n=40, temperatura=0.8, top_k=40, fin=None):
        s.eval()
        for _ in range(n):
            logits, _ = s(idx[:, -s.cfg["contexto"]:])
            logits = logits[:, -1, :] / temperatura
            v, _ = torch.topk(logits, top_k); logits[logits < v[:, [-1]]] = -float("inf")
            nuevo = torch.multinomial(F.softmax(logits, -1), 1)
            idx = torch.cat([idx, nuevo], 1)
            if fin is not None and nuevo.item() == fin: break
        return idx
    @torch.no_grad()
    def logprob(s, ids):
        """Qué tan 'natural' le parece una oración (para los exámenes de gramática)."""
        s.eval()
        x = torch.tensor([ids[:-1]]); y = torch.tensor([ids[1:]])
        logits, _ = s(x[:, -s.cfg["contexto"]:])
        lp = F.log_softmax(logits, -1).gather(2, y[:, -logits.shape[1]:].unsqueeze(-1))
        return lp.sum().item()
