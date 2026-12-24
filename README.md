# Kevin Avião ✈️

Aplicativo Android em português para ver aviões ao vivo perto de você: onde
estão, a que distância, altura, velocidade, companhia, modelo e — quando a
fonte pública tem a rota — de onde o voo saiu e para onde ele vai.

É um aplicativo pequeno e direto, feito para curiosidade: ouviu um avião
passando, abre o Kevin Avião e descobre quem é.

## Telas

| Aviões ao vivo no mapa | Detalhes do voo |
|---|---|
| <img src="docs/telas/tela-principal.svg" alt="Tela principal do Kevin Avião 2.7 com aviões ao vivo num raio de 50 km, dado novo a cada 10 segundos e Girar comigo ligado" width="260" height="578"> | <img src="docs/telas/detalhe-guarulhos-salvador.svg" alt="Detalhes de um voo da LATAM de Guarulhos para Salvador, com altura e velocidade em português simples" width="260" height="578"> |
| **Outro voo detalhado** | **Lista de aviões por perto** |
| <img src="docs/telas/detalhe-viracopos-belo-horizonte.svg" alt="Detalhes de um voo da Azul de Viracopos para Belo Horizonte, com altura e velocidade em português simples" width="260" height="578"> | <img src="docs/telas/lista-avioes-por-perto.svg" alt="Lista de aviões por perto no Kevin Avião, com companhia, modelo, distância, altura, velocidade e rota em português simples" width="260" height="578"> |

## Como funciona

- Nada aparece até você apertar **📍 Minha posição**. Aí o aplicativo pede a
  localização e usa a sua posição como centro do mapa. Sem permissão, com a
  localização desligada ou sem GPS, ele não inventa uma cidade: pede a
  localização de novo, sem mostrar avião de outro lugar.
- Raio de busca de 25, 50, 100 ou 150 km. Dado novo é buscado a cada
  10 segundos — ritmo seguro para as fontes públicas, sem abusar delas.
  Três fontes de aviões revezam a busca; se uma estiver no limite ou
  falhar, a próxima tenta. Se nenhuma conseguir buscar, o aplicativo
  avisa com honestidade e mostra o último dado bom com o horário dele,
  em vez de fingir que o céu está vazio. Entre
  uma busca e outra, cada avião anda suavemente no mapa pela velocidade e
  pelo rumo que ele mesmo transmitiu (estimativa de no máximo 45 segundos).
  Quando o dado novo chega, a posição desliza até a correção em vez de
  pular, e o painel não treme na atualização — então o movimento é contínuo
  e parece ao vivo sem martelar a fonte. Com o aplicativo escondido ou pausado, nada é buscado.
- O radar abre girando junto com você (**🧭 Girar comigo**): avião na
  sua frente aparece em cima do mapa, atrás aparece embaixo. Se
  preferir o mapa parado, com o Norte sempre pra cima, é só desligar
  no botão — o aplicativo lembra da sua escolha na próxima abertura.
- Toque num avião do mapa ou da lista para ver os detalhes. Toque de
  novo no mesmo avião para desmarcar.
- Códigos traduzidos em português simples: `GLO = Gol`, `AZU = Azul`,
  `TAM = LATAM`, matrícula brasileira/americana, modelo (`B38M` = Boeing 737
  MAX 8, `E50P` = Phenom 100 etc.).
- Origem e destino com cidade, país e nome do aeroporto em português quando
  a fonte informa, por exemplo “São Paulo, Brasil — Aeroporto Internacional
  de São Paulo/Guarulhos (GRU)”, “São Paulo, Brasil — Aeroporto de Congonhas
  (CGH)” e “Campinas, Brasil — Aeroporto Internacional de Viracopos (VCP)”.
  Se a fonte não trouxer o nome do aeroporto, ele não é inventado.
- Botão para compartilhar a lista e botão para buscar o voo na internet quando
  a rota não aparece na fonte pública.

## Privacidade

- A sua posição **não fica salva** no aparelho. Só a escolha do
  **Girar comigo** (ligado ou desligado) fica guardada.
- Como em qualquer mapa, só o centro da busca (latitude/longitude aproximadas
  da área) é enviado à fonte de dados para ela responder quais aviões estão
  por perto.
- Sem conta, sem cadastro, sem anúncios e sem rastreamento próprio.

## Fontes de dados e limites

- Posições ADS-B ao vivo: [OpenSky Network](https://opensky-network.org),
  [adsb.lol](https://adsb.lol) e [adsb.fi](https://adsb.fi) revezando a
  busca, APIs públicas sem chave. Os dados públicos da adsb.lol estão sob
  a Open Database License (ODbL 1.0). A adsb.fi é open data para uso
  pessoal e não comercial, com crédito — obrigado, adsb.fi!
- Origem/destino prováveis pelo número do voo: VRS standing data servida pela
  adsb.lol (CC0 1.0) e, como reserva, [adsbdb](https://www.adsbdb.com).
  O avião não transmite origem nem destino, então é **rota provável pelo
  número do voo**; o aplicativo confere se ela combina com a posição atual
  antes de mostrar.
- Nem todo avião aparece: aeronave pequena, helicóptero ou quem está sem
  transmissor pode não entrar. Pode haver alguns segundos de atraso.
- Precisa de internet. **Não serve para navegação nem segurança de voo.**

Detalhes em [FONTES-E-LICENCAS.md](FONTES-E-LICENCAS.md).

## Instalar

Baixe o APK da página de *Releases* do repositório e abra
no Android. Como é um aplicativo fora da Play Store, o Android vai pedir para
permitir a instalação a partir do navegador ou gerenciador de arquivos usado.

Requisitos: Android 8.0 (API 26) ou mais novo.

## Compilar

Android nativo em Java, sem Gradle e sem biblioteca externa. Precisa de JDK 17+
e Android SDK com build-tools 35.0.0 e plataforma android-35.

```bash
./build.sh
```

Sem chave de assinatura, o script gera o APK não assinado (não instala). Para
gerar o APK instalável — e para instalar por cima de uma versão anterior
mantendo os dados, usando **a mesma chave** dela:

```bash
KEYSTORE=/caminho/privado/kevin-aviao.keystore \
KEYSTORE_PASS='senha-da-chave' \
./build.sh
```

A chave privada e as senhas nunca ficam no repositório.

## A história, sem maquiagem

O dono deste projeto não sabe programar. Não tem noção nenhuma de
código — e mesmo assim este projeto existe. Foi assim:

A **ideia foi dele**: ouvir um avião passando e conseguir descobrir,
no celular e em português simples, quem é aquele avião, de onde ele
saiu e para onde ele vai, sem propaganda e sem código confuso.

A **construção foi em parceria com o Kevin**, um assistente de IA
chamado Muse. O Kevin escreveu o código; o dono do projeto testou
tudo no celular de verdade, disse o que estava confuso, o que tinha
quebrado e o que ele queria diferente — e o Kevin corrigia. Foi
versão após versão, um orientando e o outro construindo, até chegar
nesta 2.7 que você pode baixar.

Ninguém aqui finge ser programador. Contamos a história do jeito que
ela aconteceu porque é verdade — e porque ela pode animar outras
pessoas: hoje dá para tirar uma ideia do papel mesmo sem saber
programar, testar com as próprias mãos e depois abrir o projeto para
a comunidade melhorar junto.

## Licença

[MIT](LICENSE). Os dados de voo pertencem às fontes citadas acima, nas
licenças delas.

## English / Español

Kevin Avião is a free, ad-free Android flight radar app: live planes near you on a compass radar, with distance, altitude, speed, airline, aircraft model and probable route. Live ADS-B flight tracker for plane spotting — hear a plane overhead, open the app and find out which flight it is.

Kevin Avião es una aplicación Android gratuita y sin anuncios para ver aviones en vivo cerca de ti: radar de vuelos con distancia, altura, velocidad, compañía, modelo y ruta probable. Rastreador de vuelos ADS-B en tiempo real.

Keywords: flight radar, live flight tracker, plane tracker, ADS-B, aircraft radar, plane spotting, radar de vuelos, aviones en vivo.
