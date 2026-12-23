# Kevin Avião — fontes e licenças

- Código próprio, Android nativo (Java), sem biblioteca externa.
- Dados de voo ao vivo (ADS-B), APIs públicas sem chave, em rotação
  (cada ciclo usa a próxima fonte; se uma falhar ou estiver no limite,
  tenta a seguinte):
  - OpenSky Network — https://opensky-network.org
  - adsb.lol — https://adsb.lol (dados públicos da adsb.lol sob Open
    Database License, ODbL 1.0, com crédito no aplicativo e neste arquivo)
  - adsb.fi — https://adsb.fi (open data em
    https://opendata.adsb.fi/api/, endpoint público
    /v3/lat/{lat}/lon/{lon}/dist/{dist_nm}, até 250 NM, formato
    compatível com ADS-B Exchange v2; limite público de 1 pedido por
    segundo; uso pessoal e não comercial, com crédito à adsb.fi e link
    para a página dela nos créditos do aplicativo e neste arquivo,
    conforme os termos em https://github.com/adsbfi/opendata)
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
- 2.2: corrige aviões fora do círculo ao trocar o raio — filtro imediato
  de quem saiu do raio novo, busca nova forçada (sem trava de 4 segundos),
  resultado de busca antiga descartado e desenho recortado no círculo.
- 2.3: botão **🧭 Girar comigo**
  (na época desligado ao abrir; o padrão mudou na 2.6). Ligado, usa a bússola do aparelho (sensor de rotação,
  com reserva de campo magnético + acelerômetro, sem permissão nova) para
  girar o mapa junto com o corpo: avião na frente aparece em cima, atrás
  embaixo. Giro suavizado com zona morta para não tremer parado; letras
  N/S/L/O acompanham a direção real sempre em pé; nomes dos voos em pé;
  bico de cada avião compensado pelo giro; toque para selecionar usa as
  mesmas coordenadas giradas. Sem bússola, avisa e mantém o Norte pra cima.
- 2.4: desmarcar avião tocando de novo nele
  (mapa e lista, girado ou fixo). Falha de busca tratada sem enganar:
  guarda horário/fonte/raio da última busca boa e nunca avança esse
  horário em falha; sem dado bom, mapa/lista/status dizem “não consegui
  buscar agora, vou tentar de novo” em vez de “nenhum avião”; com dado
  bom, mostra o dado antigo com o horário dele e avisa se o raio novo
  ainda não foi buscado. Nova tentativa automática com espera crescente
  (15 s, 30 s, 60 s), pausa por fonte após falha (OpenSky 90 s,
  adsb.lol 45 s) alternando a fonte na tentativa seguinte, troca rápida
  de raio agrupada (só o último raio, uma busca) e botão Atualizar
  forçando tentativa imediata. Contagem/lista/mapa sincronizados pelo
  raio atual: avião fora do círculo sai da contagem, e avião dentro do
  raio pelo dado da fonte não fica invisível por posição mostrada
  estimada fora do círculo.
- 2.5: terceira fonte de aviões, a
  adsb.fi open data (sem chave, endpoint v3, formato ac[] igual ao da
  adsb.lol, crédito nos créditos do app). As três fontes (OpenSky,
  adsb.lol e adsb.fi) entram em rotação: cada busca começa na próxima
  fonte, cada uma com sua pausa após falha (OpenSky 90 s, adsb.lol e
  adsb.fi 45 s), retry alternando para fonte livre e sucesso em
  qualquer uma limpando o aviso. Ciclo de busca boa de 10 s para 15 s
  (cada fonte só é chamada a cada ~45 s), mantendo o movimento contínuo
  no mapa entre buscas e o botão Atualizar forçando tentativa nas três.
  Motivo: em rede com IP compartilhado (CGNAT) o limite gratuito das
  duas fontes anteriores estourou e o app ficou sem achar nada, só com
  o aviso honesto de falha. Status honesto da 2.4 mantido.
- 2.6: **🧭 Girar comigo** abre ligado na
  primeira vez, porque o radar girando é mais intuitivo para caçar o
  avião (frente do mapa é a frente da pessoa). O botão continua para
  desligar e voltar ao mapa parado com o Norte pra cima, e o app lembra
  da última escolha da pessoa (só o ligado/desligado fica salvo no
  aparelho, via SharedPreferences; direção e posição nunca são salvas).
  Sem bússola no aparelho, avisa em português simples, mantém o Norte
  pra cima e guarda desligado para não avisar a cada abertura. Resto
  igual à 2.5: três fontes em rotação, ciclo de 15 s, status honesto,
  desmarcar tocando de novo.
- 2.7: as três fontes agora se juntam sem apagar avião na troca: avião visto por uma fonte continua no radar por até 70 s mesmo se a próxima não o vir, e o detalhe avisa "Sinal fraco agora" após 25 s sem dado novo. Busca de volta a 10 s revezando OpenSky, adsb.lol e adsb.fi. Texto de altura corrigido e proteção contra rumo momentâneo absurdo da fonte (avião andando de ré).
