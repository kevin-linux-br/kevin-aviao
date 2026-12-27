# Kevin Avião ✈️

Aplicativo Android gratuito e sem anúncios para ver aviões ao vivo perto de
você, em português, inglês ou espanhol simples: onde estão, a que distância,
altura, velocidade, companhia, modelo e — quando a fonte pública tem a
rota — de onde o voo saiu e para onde ele vai.

É um aplicativo pequeno e direto, feito para curiosidade: ouviu um avião
passando, abre o Kevin Avião e descobre quem é. Toque num avião e o painel
de informações abre sobre o radar, com desenho do tipo de aeronave, clima do
aeroporto de destino, que horas são agora na origem e no destino, e até
"onde olhar no céu" quando o centro é a sua posição.

**Versão atual: 2.33** (Android 8.0 / API 26 ou mais novo).

## Telas

<p>
  <img src="docs/telas/radar-pt-233.svg" alt="Radar em português com aviões ao vivo e nomes dos voos" width="220">
  <img src="docs/telas/painel-tam-pt-233.svg" alt="Painel de informações de um voo da LATAM sobre o radar" width="220">
  <img src="docs/telas/lista-en-233.svg" alt="Lista de aviões próximos em inglês" width="220">
  <img src="docs/telas/radar-es-233.svg" alt="Radar em espanhol com aviões ao vivo" width="220">
</p>

## Como funciona

- Ao abrir, o aplicativo volta direto para a **sua posição** (a permissão de
  localização é pedida só na primeira vez) e o radar já abre girando junto
  com você (**🧭 Girar comigo** ligado): avião na sua frente aparece em
  cima, atrás aparece embaixo, com as 8 posições da bússola na borda.
  Desligar o giro vale só naquela sessão; o botão **📍 Minha posição**
  continua para voltar de um lugar buscado.
- Raio de busca de 25, 50, 100 ou 150 km. Dado novo a cada 10 segundos,
  revezando três fontes públicas de ADS-B (OpenSky, adsb.lol e adsb.fi) sem
  abusar de nenhuma. Se uma falhar, a próxima tenta; se nenhuma conseguir,
  o aplicativo avisa com honestidade e mostra o último dado bom com o
  horário dele, em vez de fingir que o céu está vazio. Entre buscas, cada
  avião anda suavemente pela velocidade e rumo que ele mesmo transmitiu.
- Busca de lugar no mundo todo (cidade, aeroporto ou país — país cai na
  capital), com sugestões enquanto digita. Em lugar buscado, a distância é
  "do centro buscado" e não há dica de onde olhar, porque ela só faz
  sentido na sua posição.
- Toque num avião do radar ou da lista para abrir o painel sobre a área do
  radar; ele rola por dentro, com botão Fechar fixo. Fechar mantém a
  seleção; tocar de novo no mesmo avião desmarca.
- Códigos traduzidos em linguagem simples: `GLO = Gol`, `AZU = Azul`,
  `TAM = LATAM`, modelo (`B38M` = Boeing 737 MAX 8, `C208` = Cessna
  Caravan monomotor etc.), com silhueta própria por formato real de
  aeronave — helicóptero, turboélice, jato de 2, 3 ou 4 motores e mais,
  cruzando 2.614 códigos de modelo da lista mundial ICAO.
- Origem e destino com cidade, país e nome do aeroporto quando a fonte
  informa, clima do destino traduzido e hora local da origem e do destino
  convertida de verdade (tabela de fusos de mais de 6.600 aeroportos
  embutida, funciona sem internet para esse cálculo).
- O que o piloto selecionou (altura/rumo selecionados, modos do piloto
  automático, vento e temperatura lá em cima) só aparece quando a fonte
  transmite de verdade — campo ausente, linha ausente. Nada é inventado:
  sem rota confiável, sem destino, sem hora de chegada chutada.
- Militar aparece em laranja, voando em azul, no solo em cinza pequeno;
  o selecionado ganha anel e triângulo na cor dele, sem amarelo.
- Favoritos, compartilhar a lista e buscar o voo na internet.
- Português, inglês e espanhol completos, trocando na hora.

## Privacidade e permissões

Permissões pedidas, e só estas:

- **Localização** (precisa e aproximada): para centrar o radar em você e
  dizer onde olhar no céu. A posição **não fica salva** e não vai para
  servidor do projeto (não há servidor do projeto); só o centro da busca é
  enviado à fonte de dados, como em qualquer mapa.
- **Internet** e **estado da rede**: para buscar os aviões e saber se há
  conexão.

Sem conta, sem cadastro, sem anúncios e sem rastreamento próprio.

## Fontes de dados e limites

- Posições ADS-B ao vivo: [OpenSky Network](https://opensky-network.org),
  [adsb.lol](https://adsb.lol) (dados sob ODbL 1.0) e
  [adsb.fi](https://adsb.fi) (uso pessoal e não comercial, com crédito —
  obrigado, adsb.fi!), revezando a busca.
- Rota provável pelo número do voo: VRS standing data via adsb.lol (CC0) e,
  como reserva, [adsbdb](https://www.adsbdb.com) — dados de rota de David
  Taylor (Edimburgo) e Jim Mason (Glasgow), dados de aeronave do
  PlaneBase. O avião não transmite origem nem destino, então é **rota
  provável**, conferida contra a posição atual antes de mostrar.
- Clima do destino: METAR público da NOAA Aviation Weather Center,
  traduzido. Busca de lugares: OpenStreetMap/Nominatim
  (© OpenStreetMap contributors, ODbL). Fusos por aeroporto: OpenFlights
  (ODbL) / OurAirports (domínio público). Modelos: códigos ICAO Doc 8643
  via conjunto aberto MIT, silhuetas próprias.

Detalhes, créditos completos e os termos de cada fonte em
[FONTES-E-LICENCAS.md](FONTES-E-LICENCAS.md). **Atenção:** a licença MIT
vale para o código deste projeto; os dados continuam sob os termos de cada
fonte (por exemplo, OpenSky e adsb.fi não permitem uso comercial sem
acordo com elas). Quem reutilizar o código é responsável por respeitar os
termos das fontes.

- Nem todo avião aparece: aeronave pequena, helicóptero ou quem está sem
  transmissor pode não entrar. Pode haver alguns segundos de atraso.
- Precisa de internet. **Não serve para navegação nem segurança de voo.**
  Sem garantia de nenhum tipo.

## Instalar

Baixe o APK da página de *Releases* do repositório e abra no Android. Como
é um aplicativo fora da Play Store, o Android vai pedir para permitir a
instalação a partir do navegador ou gerenciador de arquivos usado.

Requisitos: Android 8.0 (API 26) ou mais novo.

## Compilar

Android nativo em Java, sem Gradle e sem biblioteca externa. Precisa de
JDK 17+ e Android SDK com build-tools 35.0.0 e plataforma android-35.

```bash
./build.sh
```

Sem chave de assinatura, o script gera o APK não assinado (não instala).
Para gerar o APK instalável — e para instalar por cima de uma versão
anterior mantendo os dados, usando **a mesma chave** dela:

```bash
KEYSTORE=/caminho/privado/kevin-aviao.keystore \
KEYSTORE_PASS='senha-da-chave' \
./build.sh
```

A chave privada e as senhas nunca ficam no repositório.

## A história, sem maquiagem

O dono deste projeto não sabe programar. Não tem noção nenhuma de código —
e mesmo assim este projeto existe. Foi assim:

A **ideia foi dele**: ouvir um avião passando e conseguir descobrir, no
celular e em português simples, quem é aquele avião, de onde ele saiu e
para onde ele vai, sem propaganda e sem código confuso.

A **construção foi em parceria com o Kevin**, um assistente de IA chamado
Muse. O Kevin escreveu o código; o dono do projeto testou tudo no celular
de verdade, filmou a tela, disse o que estava confuso, o que tinha
quebrado e o que ele queria diferente — e o Kevin corrigia. Foi versão
após versão, um orientando e o outro construindo, até chegar nesta 2.33.

Ninguém aqui finge ser programador. Contamos a história do jeito que ela
aconteceu porque é verdade — e porque ela pode animar outras pessoas: hoje
dá para tirar uma ideia do papel mesmo sem saber programar, testar com as
próprias mãos e depois abrir o projeto para a comunidade melhorar junto.
Ajuda é bem-vinda: abra uma issue ou mande um pull request.

## Licença

[MIT](LICENSE) — use, copie, modifique e distribua, mantendo o aviso de
copyright. Os dados de voo, clima, lugares e tabelas pertencem às fontes
citadas, nas licenças delas (veja
[FONTES-E-LICENCAS.md](FONTES-E-LICENCAS.md)). O programa é entregue como
está, sem garantia.

---

## English

**Kevin Avião** is a free, ad-free Android flight radar app in Portuguese,
English and Spanish: live planes near you on a rotating compass radar, with
distance, altitude, speed, airline, aircraft model and silhouette, probable
route, destination airport weather, and local time at origin and
destination. Hear a plane overhead, open the app, tap the plane and find
out which flight it is — including where to look in the sky when the radar
is centered on your position. Live ADS-B data refreshes every 10 seconds
from public sources (OpenSky, adsb.lol, adsb.fi). No account, no ads, no
tracking; your position is never saved. Not for navigation or flight
safety. Code is MIT-licensed; data remains under each source's own terms.

Screenshots: [live radar in Portuguese](docs/telas/radar-pt-233.svg),
[flight information panel](docs/telas/painel-tam-pt-233.svg),
[nearby planes list in English](docs/telas/lista-en-233.svg) and
[live radar in Spanish](docs/telas/radar-es-233.svg).

Keywords: flight radar, live flight tracker, plane tracker, ADS-B,
aircraft radar, plane spotting, planes overhead, flight tracker app,
aviation radar, nearby flights.

## Español

**Kevin Avião** es una aplicación Android gratuita y sin anuncios, en
portugués, inglés y español, para ver aviones en vivo cerca de ti en un
radar de brújula que gira contigo: distancia, altura, velocidad,
compañía, modelo y silueta del avión, ruta probable, clima del aeropuerto
de destino y hora local en el origen y el destino. Escuchas un avión,
abres la aplicación, tocas el avión y descubres qué vuelo es, incluso
hacia dónde mirar en el cielo cuando el radar está en tu posición. Datos
ADS-B en vivo cada 10 segundos de fuentes públicas (OpenSky, adsb.lol,
adsb.fi). Sin cuenta, sin anuncios y sin rastreo; tu posición nunca se
guarda. No sirve para navegación ni seguridad de vuelo. Código con
licencia MIT; los datos siguen bajo los términos de cada fuente.

Capturas: [radar en vivo en portugués](docs/telas/radar-pt-233.svg),
[panel de información de un vuelo](docs/telas/painel-tam-pt-233.svg),
[lista de aviones cercanos en inglés](docs/telas/lista-en-233.svg) y
[radar en vivo en español](docs/telas/radar-es-233.svg).

Palabras clave: radar de vuelos, aviones en vivo, rastreador de vuelos,
ADS-B, radar de aviones, vuelos cercanos, avión que pasa.
