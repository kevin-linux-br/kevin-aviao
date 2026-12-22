# Kevin Avião — fontes e licenças

- Código próprio, Android nativo (Java), sem biblioteca externa.
- Dados de voo ao vivo (ADS-B), APIs públicas sem chave:
  - OpenSky Network — https://opensky-network.org (fonte principal tentada)
  - adsb.lol — https://adsb.lol (reserva automática se a OpenSky não responder;
    dados públicos da adsb.lol sob Open Database License, ODbL 1.0, com crédito
    no aplicativo e neste arquivo)
- Origem/destino prováveis pelo número do voo (callsign), sem chave:
  - VRS standing data servida pela adsb.lol em
    https://vrs-standing-data.adsb.lol/routes/ — dados de rota do Virtual Radar
    Server standing data, CC0 1.0. Consulta ao vivo por callsign, com cache só
    em memória no aparelho.
  - adsbdb — https://www.adsbdb.com — reserva quando a fonte acima não
    tem a rota, ela não combina com a posição atual ou faltam país/nome do
    aeroporto para completar a exibição. Consulta ao vivo por
    callsign, com cache curto só em memória; nenhuma base é copiada, publicada
    ou incorporada ao aplicativo. Os dados de rota da adsbdb são creditados a
    David Taylor (Edimburgo) e Jim Mason (Glasgow).
  - O ADS-B não transmite origem/destino. É rota provável pelo número do voo;
    o aplicativo confere se ela combina com a posição atual antes de mostrar.
    Sem rota confiável, oferece
    botão para buscar o voo na internet, levando só callsign ou matrícula.
- Nada aparece até a pessoa apertar **📍 Minha posição**. Aí o aplicativo pede
  a localização e usa a posição dela como centro do mapa. A posição não é
  salva; só o centro da busca é enviado à fonte de dados. Sem permissão, com a
  localização desligada ou sem GPS, nenhum centro falso é usado: o aplicativo
  pede a localização de novo.
- Ícone desenhado por código (vetor próprio).

- 1.2: rota em português simples e sem repetir — na lista “Saiu de X — indo pra Y”;
  no detalhe, linhas “🧭 Saiu de X / 🏁 Indo pra Y” uma vez só, sem nome comprido
  de aeroporto. Posição virou “Está a N km daqui, pro lado …” e saiu o
  “voando pra <ponto cardeal>”, que confundia com o destino.

- 1.3: aviso simplificado para só “Rota provável pelo número do voo.”

- 1.4: traduz códigos na lista e no detalhe — companhia (GLO=Gol, AZU=Azul,
  TAM=LATAM, THY=Turkish etc.), matrícula brasileira/americana e modelo
  (B38M=737 MAX 8, E50P=Phenom 100, helicópteros etc.).
- 1.5: versão geral, sem cidade pessoal como padrão (a reserva dela foi
  removida na 1.6).
- 1.6: só a própria localização. Sem cidade reserva nem botão de cidade;
  os aviões só começam a aparecer depois de apertar **📍 Minha posição**.
- 1.7: país de origem/destino em português na lista e no detalhe
  (ex.: El Calafate, Argentina; Cape Town, África do Sul), usando o país da
  fonte quando ela informa e o prefixo ICAO do aeroporto como reserva.
- 1.8: nome do aeroporto de origem/destino em português quando a fonte
  informa (ex.: Guarulhos, Congonhas, Viracopos), traduzindo os termos
  genéricos da fonte (“International Airport” vira “Aeroporto
  Internacional”). Sem nome na fonte, nada é inventado: fica cidade, país
  e código, como antes.
- 1.9: movimento ao vivo sem abusar da fonte — dado novo a cada 10 segundos
  (antes 15), com trava de 4 segundos entre buscas, sem buscar com o
  aplicativo escondido/pausado e nova tentativa da fonte principal só após
  5 minutos de falha. Entre buscas, a posição de cada avião é estimada pela
  velocidade/rumo transmitidos (avanço limitado a 30 segundos) e corrigida
  pelo dado real seguinte; o mapa redesenha cerca de 4 vezes por segundo e a
  distância do avião selecionado acompanha a estimativa.
- 2.0: movimento contínuo sem tremida — o mapa redesenha ~30 vezes por
  segundo (um quadro por vez), cada avião mantém a posição mostrada entre
  buscas (identificado pelo código do transmissor) e desliza até a correção
  do dado novo em vez de pular; velocidade/rumo mostrados também suavizam.
  O painel não treme na atualização: o texto do topo não é trocado durante a
  busca periódica, status/detalhe têm altura reservada e a lista reaproveita
  os cartões existentes, só trocando o texto de quem mudou. Estimativa
  limitada a 45 segundos.
- 2.1: removidos o botão e o feixe de radar, que confundiam a tela; o
  fluxo fica só apertar **📍 Minha posição** e ver os aviões. O resto segue
  igual à 2.0.
