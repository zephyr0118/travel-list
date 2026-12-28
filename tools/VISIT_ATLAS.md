# 8.5.1 景区游览图

随包的 `app/src/main/assets/visits/catalogue.json` 编排了 44 处景点的 237 条游览步骤。222 个点带坐标，部分景点共用一幅图，共有 42 幅离线矢量图。目录不覆盖全部目的地。其他景点可使用行程中有依据的游览说明和站点位置。步道以实际收录的线段为准，编号表示游览顺序，不推断开放状态或可通行路线。

## 来源与许可

景区底图与据此提取的坐标数据 © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright)，采用 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 许可。可从本仓库 assets/visits 取得这些数据，在同一许可下使用。原始区域摘录来自 [Geofabrik](https://download.geofabrik.de/asia.html)。游览说明单独编写。构建输入的 SHA-256 如下。

| 区域 | PBF SHA-256 |
| --- | --- |
| china | 4e8717ff78b8676f526e86797587ec25397da69e45c45bfabce41e1c3d878da6 |
| kansai | 43768c8ff7537f56993ab7061d063055e7ea2b2eedbf9428de9c0bbac8b26408 |
| kanto | 7b4137083d27dcff8c8db2a730ec703b5b8e83766449a4cdd612eebff928848f |

## 重新提取

使用与 `national_atlas.py` 相同的 PBF 和对应节点索引，在仓库根目录依次执行下列命令。WORK 是本机工作目录，区域范围由 `visit_areas.json` 指定。脚本只打包目录引用的地图。更新源数据后须核对坐标变化和点位身份，缺失或偏移会阻止打包。

```sh
python tools/visit_atlas.py china china.pbf china.nodes --work WORK
python tools/visit_atlas.py kansai kansai.pbf kansai.nodes --work WORK
python tools/visit_atlas.py kanto kanto.pbf kanto.nodes --work WORK
python tools/visit_atlas.py pack --work WORK --out app/src/main/assets/visits
```
