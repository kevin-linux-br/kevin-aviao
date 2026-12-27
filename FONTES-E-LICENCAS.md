# Kevin Avião — fontes, créditos e licenças

O código deste projeto é MIT (veja [LICENSE](LICENSE)). **Os dados não são
do projeto**: cada fonte abaixo continua sob os termos dela. Quem usar,
copiar ou redistribuir o aplicativo precisa respeitar os termos de cada
fonte — a licença MIT do código não concede direito nenhum sobre os dados.
Créditos também aparecem dentro do aplicativo, na tela de ajuda/créditos.

## Aviões ao vivo (ADS-B), em rotação, dado novo a cada 10 segundos

- **OpenSky Network** — https://opensky-network.org
  Termos: https://opensky-network.org/about/terms-of-use — uso para
  pesquisa e educação sem fins lucrativos; uso comercial ou uso
  operacional da API em produto/serviço ao vivo exige licença escrita da
  OpenSky. Publicações com dados da OpenSky devem citar: Schäfer,
  Strohmeier, Lenders, Martinovic & Wilhelm, "Bringing Up OpenSky: A
  Large-scale ADS-B Sensor Network for Research", IPSN 2014.
- **adsb.lol** — https://adsb.lol
  Dados públicos sob **Open Database License (ODbL 1.0)**:
  https://opendatacommons.org/licenses/odbl/1-0/ — crédito à adsb.lol e
  bases derivadas sob a mesma licença.
- **adsb.fi** — https://adsb.fi
  Open data para **uso pessoal e não comercial**, com crédito à adsb.fi e
  link para a página dela. Termos: https://github.com/adsbfi/opendata
  (limite público de 1 pedido por segundo; o aplicativo respeita esse
  limite). Uso comercial ou taxa maior: falar com a adsb.fi.

## Rota provável e identidade

O avião não transmite origem nem destino. O "saiu de / indo pra" é rota
provável pelo número do voo, conferida contra a posição atual antes de
mostrar; sem rota confiável, nada é inventado.

- **VRS standing data** (Virtual Radar Server), servida pela adsb.lol em
  https://vrs-standing-data.adsb.lol/routes/ — dados de rota **CC0 1.0**.
  Consulta ao vivo por número de voo, cache só em memória no aparelho.
- **adsbdb** — https://www.adsbdb.com — reserva de rota e identidade da
  aeronave (tipo, matrícula, dono) ao tocar num avião. Dados de aeronave
  do **PlaneBase**; dados de rota são trabalho de **David Taylor
  (Edimburgo) e Jim Mason (Glasgow)** e não podem ser copiados, publicados
  ou incorporados a outras bases sem permissão explícita de David J.
  Taylor. O aplicativo só consulta ao vivo, com cache curto em memória;
  nenhuma base é copiada ou embutida. Conversão ICAO para matrícula
  americana: Guillaume Michel. Código da adsbdb: MIT
  (https://github.com/mrjackwills/adsbdb).

## Clima do aeroporto de destino

- **NOAA Aviation Weather Center** — https://aviationweather.gov —
  relatórios METAR públicos do governo dos EUA (domínio público),
  traduzidos para português/inglês/espanhol simples pelo aplicativo.
  Crédito à NOAA/AWC.

## Busca de lugares

- **OpenStreetMap / Nominatim** — https://www.openstreetmap.org —
  dados © OpenStreetMap contributors, sob **ODbL 1.0**
  (https://www.openstreetmap.org/copyright). O aplicativo se identifica
  com User-Agent próprio e busca só quando a pessoa digita e escolhe uma
  sugestão. Política de uso do Nominatim público:
  https://operations.osmfoundation.org/policies/nominatim/ — uso leve,
  no máximo 1 pedido por segundo no total do aplicativo; quem for usar em
  escala, comercialmente ou com autocompletar pesado deve usar instância
  própria ou provedor contratado, conforme a política.

## Tabelas embutidas no aplicativo

- **Modelos de aeronave**: códigos ICAO Doc 8643 (2.614 códigos)
  agrupados por formato real (quantidade/posição de motores, helicóptero,
  turboélice, pistão etc.), a partir do conjunto aberto
  **tedtop/icao-aircraft-types** (MIT), com fonte em
  https://doc8643.icao.int. As silhuetas desenhadas são próprias do
  projeto; nenhum desenho de terceiro foi copiado.
- **Fusos horários por aeroporto**: tabela aeroporto → fuso (6.671 códigos
  ICAO e 5.515 IATA) derivada de **OpenFlights** (airports.dat, sob
  **ODbL 1.0**, crédito a OpenFlights.org e contribuidores,
  https://openflights.org/data) com dados de origem **OurAirports**
  (domínio público, https://ourairports.com/data). Usada só para mostrar
  que horas são agora na origem e no destino, sem internet.

## Outros

- **GitHub API** (api.github.com): só para avisar se saiu versão nova
  deste projeto. Nenhum dado pessoal é enviado.
- Botão "buscar voo na internet": abre a busca do navegador da pessoa
  levando só o número do voo ou a matrícula.
- Ícone e desenhos: vetores próprios, desenhados por código.
- Código próprio, Android nativo em Java, sem biblioteca externa.

## Privacidade e limites

- A posição da pessoa não é salva nem enviada a servidor do projeto (não
  há servidor do projeto). Só o centro da busca é enviado à fonte de
  dados para ela responder quais aviões estão por perto.
- Sem conta, sem cadastro, sem anúncios e sem rastreamento próprio.
- Nem todo avião aparece: aeronave pequena, helicóptero ou quem está sem
  transmissor pode não entrar. Pode haver segundos de atraso.
- **Não serve para navegação nem segurança de voo.** Sem garantia de
  nenhum tipo, como diz a licença MIT.
