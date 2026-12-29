"""Reviewed Commons photo bindings for public landmarks only.

Titles and source identifiers are metadata. No photograph is distributed
here. The Action API must confirm each current file licence, page and hash.
A matching public place name, city and ID are all required.
"""
from __future__ import annotations

from typing import NamedTuple


class Review(NamedTuple):
    city: str
    name: str
    title: str
    source_id: str
    sha1: str
    date: str = "2026-12-27"
    alternatives: tuple[tuple[str, str, str], ...] = ()

    @property
    def views(self):
        return ((self.title, self.source_id, self.sha1), *self.alternatives)


PHOTOS: dict[str, Review] = {
    # Historic arcade view. Applies to the pedestrian street, never a shop.
    "w520336814": Review("佛山市","华盖路步行街","Huagai Pedestrian Street, Daliang, Shunde.JPG",
                        "M26726080","77ca64d8bbf2073205b57f0a0a31cbf720f427cc","2026-12-29"),
    # A view of the 进士牌坊 in the village, never a navigation or entry pin.
    "w1248796466": Review("佛山市", "逢简水乡", "ZeonSiPaaiFong.jpg", "M104729303",
                        "b4d1cdd9265e226dc32cc6995174f3b4e119f300", "2026-12-29"),
    "Q11609487": Review("南京市", "国民政府主席官邸旧址", "Mei-ling Villa, Nov 2017 (1).jpg",
                        "M64439493", "f3c33b26b6c6fe160f79ac3131f54d3ba8b26839", "2026-12-29", (
                            ("Meiling Gong 2.jpg", "M113456632", "469d62b04bdf8c66029f15f1d97cbb47e0d23be4"),
                            ("Mei-ling Villa, Nov 2017 (2).jpg", "M64439495", "66e4b3ca7abdcae976a3df9ce81fd19da495dc8f"))),
    "w91997119": Review("南京市", "愚园", "漢服を着る大学生たちは小舟に乗る.jpg",
                        "M107621156", "e2d98096ee733dc82f4766ec5a830297c20b3dfd","2026-12-28"),
    "w852229507": Review("東京", "すみだリバーウォーク", "すみだリバーウォークと東京スカイツリー20240407-IMG 0575.jpg",
                         "M147956390", "af645b76b9e7863c34abe6c4608a60583399b908"),
    # This is an in-park view of Shangqing Palace. No entrance or gate binding.
    "w410202467": Review("成都市", "青城山", "青城山上清宫-山门 01.jpg",
                         "M129740166", "fa7dccf0d0f60c5bedec03e9d05bb7785eb409a1"),
    # These are the two joined pedestrian sections of one street in Nankai
    # (common OSM node 3040919381). The photograph never changes navigation.
    "w299981954": Review("天津市", "古文化街", "天津古文化街春节灯会.jpg",
                         "M159144021", "648abaddd0f0c424fed34b596c9f4944285a924f"),
    "w1094066480": Review("南京市", "南京市博物馆", "Chaotiangong Dachengdian 2018.jpg",
                          "M67407668", "795a59384e78e4e5a88186d47d1b653efcecb80b"),
    "r2142077": Review("上海市", "外滩", "The Bund, Shanghai at night.jpg",
                       "M169214693", "a01428bfc54e4ce9d7fb12c9acfa998e31b6e9d9"),
    "Q28769": Review("南京市", "明孝陵", "明孝陵明楼2019.jpg",
                     "M83958951", "c0a4ee004a80ea1d1d622c9d2c2a8c490d003dfd"),
    "w91008673": Review("東京", "本殿", "Main Hall of Sensoji.jpg",
                        "M91568531", "0a7be2c91640b14aa68ad00f09ce7dc5a1169de4"),
    "w859751371": Review("東京", "仲見世商店街", "Nakamise dori.jpg",
                         "M998074", "bf8affde47668eea5bcc47454ba60601806230ae"),
    "r9436735": Review("大阪府", "関西国際空港", "関西国際空港全体写真20220811.jpg",
                       "M122423951", "0d94c092b61e512b357bacfb13e4ec3e59e25cb4"),
    "g13532958": Review("万宁市", "石梅湾", "Shimei Bay in Wanning.jpg",
                        "M25170960", "41db44cecbf53dddf76bf795a8b62726a86c7d5c"),
    "w216373938": Review("海口市", "世纪公园", "海口世纪公园.jpg",
                         "M149639374", "a7c8f95fe7840f0a22c55261c0b10c27ed741ce1"),
    "r22578412": Review("三亚市", "椰梦长廊", "椰夢長廊 Coconut Dream Corridor - panoramio.jpg",
                        "M56706545", "43d6f0da74863e44638121045176684661bdf293"),
    "w462460504": Review("三亚市", "亚龙湾", "十一黄金周的亚龙湾 2.jpg",
                         "M28976947", "1f0604a281b2f95882975795685dddf02b9fd108"),
    "w1138190566": Review("万宁市", "兴隆热带植物园", "Xinglong Tropical Botanical Garden (10).jpg",
                          "M94174445", "4b95d11b840bfc7ecb4aeae047d89507fabb59bd"),
    "n3923183425": Review("万宁市", "万宁站", "Wanning Railway Station 20150501 105206.jpg",
                          "M49356693", "990f679f2600f1629a83b036923992a6c84052c9"),
    "w267914263": Review("福州市", "西湖公园", "福州西湖公園 福建省博物館前拱橋.jpg",
                         "M52869234", "12f6b2f295436c85ad38cfdb7bcfec7bbd66e1d0"),
    "w300425536": Review("天津市", "瓷房子", "天津瓷房子1.jpg",
                         "M139666792", "b2f3f03920aea1a3d7ba090d33d65c2def762179"),
    "w1252064980": Review("天津市", "古文化街", "天津古文化街春节灯会.jpg",
                          "M159144021", "648abaddd0f0c424fed34b596c9f4944285a924f"),
    "n273088049": Review("天津市", "天津站", "天津站夜景1.jpg",
                         "M139666791", "c11a40eb82fbdb0e3be533c2c28c6ca21b5fd8de"),
    "n7919700008": Review("香港", "香港西九龍 Hong Kong West Kowloon", "Hong Kong West Kowloon Station Atrium overview 201809.jpg",
                          "M72227420", "888d7b74919f462ef48f4a874d6e841485354de0"),
    "n9258762020": Review("甘孜藏族自治州", "木格措", "木格措湖 - panoramio.jpg",
                          "M53791250", "7726942cb513de2198cd2e903714811f51eaeb6e"),
    "Q837935": Review("澳门", "议事亭前地", "議事亭前地 Senado Square - panoramio.jpg",
                      "M54771211", "e644854dd89bbc5cbf1d880dd72bd0f93f6a99d2"),
    "r9260711": Review("北京市", "北京大兴国际机场", "北京大兴机场航站楼, 2023-02-20.jpg",
                       "M128929173", "70e8d27b990b673502629fd52d45b392b490992e"),
    "w660894418": Review("成都市", "文殊院", "成都 文殊院 - panoramio (5).jpg",
                         "M60134998", "b8ff5cb93989a69a56506c75c8998769b5f8192c"),
    "n3884441391": Review("北京市", "故宫博物院", "故宫博物院 1.jpg",
                          "M137252624", "d8dc9f27d8021da5acbab19fa03c4265a8f27c9e"),
    "n4283186307": Review("天津市", "天津之眼", "天津之眼from金刚桥.jpg",
                          "M128271518", "9df9a94dd2d79ddd670e3b6b3d07cdd531402bd5"),
    "n539260172": Review("北京市", "北京南站", "北京南站 - panoramio (1).jpg",
                         "M53659115", "c83fecd9147366e8c34844d0a840a6f811e57c33"),
    "Q1136851": Review("北京市", "什刹海", "日落下的什刹海 01.jpg",
                       "M123735271", "5b92dd83b5e674a1f954ea7cb1387b6f4ca028cc"),
    "Q15933370": Review("成都", "成都太古里", "成都太古里日间全景1.jpg",
                        "M69959668", "7234f7e0097c74681e8b1b509191819c22455ffc"),
    "Q2149114": Review("澳门", "妈阁庙", "Sanmon of A-Ma Temple.jpg",
                       "M83721881", "914fbbf277bbe1d556c7fe33fafa548a0c56dd3c"),
    "r14947605": Review("香港", "星光大道 Avenue of Stars", "2024-12-27 Avenue of Stars, Hong Kong.jpg",
                        "M157401115", "80d6c59fdf972580ddf3dbedf01c82927c0d6e62"),
    "r21176879": Review("澳门", "澳門旅遊塔 Macau Tower", "Sunset with Macau Tower 30-09-2024.jpg",
                        "M153373005", "8ca5f6b0995d436a9bcd7eec2b331ffd47a12e68"),
    "w638156366": Review("北京市", "午门", "故宫午门23.jpg",
                         "M143037418", "f774ba8f793cd0d8cf836db08b909f683c15d4cf"),
    "n1864142189": Review("南平市", "天游峰", "在武夷山虎啸岩景观台远望天游峰.jpg",
                          "M95205900", "7bde353e2e931667dbf7dcf469ebfde1cb40b1e7"),
    "n2402054329": Review("厦门市", "最美转角（三明路口）", "鼓浪屿最美拐角右侧.jpg",
                          "M81666409", "6dc174ad8d9fcdfcff11206d361c57dd70730bce"),
    "n3923323853": Review("万宁市", "神州站", "万宁神州站正门.jpg",
                          "M104271807", "dfdbb09611f722908da3bed49503bc66b105fabd"),
    "n4619876791": Review("海口市", "海口骑楼老街", "海口骑楼老街 - Haikou Arcaded Streets - 2016.01 - panoramio (1).jpg",
                          "M60244361", "eb0fed6da398b24f7f696d79876df25c8be56e51"),
    "n6263766886": Review("福州市", "上下杭", "20181004 福州上下杭 04.jpg",
                          "M73413262", "6e7b6abe55593bb34a0704878356a05b0a7151bf"),
    "n7719582540": Review("福州市", "福州南站", "福州南站 - panoramio.jpg",
                          "M54564952", "f569ee46668117a511ca8bcc9383e1de31c2005c"),
    "Q109350315": Review("南平", "九曲溪", "九曲溪.JPG",
                         "M12243235", "593c63c9fd13aeb62909174c607ffeb8216972d3"),
    "Q11123986": Review("南平", "武夷山风景名胜区", "武夷山风景区天游峰景区风光 - panoramio.jpg",
                        "M56917704", "6dc407cbb1b581ce5aabc97e6a0f8801e84ac5da"),
    "Q122927393": Review("泉州", "泉州南站", "泉州南站站房夜景.jpg",
                         "M167401280", "c86bcf624722c15e0b9d63a7a8b443772c4f3222"),
    "Q15940835": Review("福州市", "福建博物院", "福建博物院 02.jpg",
                        "M117622732", "21891e5458beaf3925001a2bd19a798b4a7b21ec"),
    "r9964491": Review("厦门市", "三丘田码头", "鼓浪屿三丘田码头之南看三丘田码头.jpg",
                       "M81666429", "8b7a3f91541a27411d15adf840b3c5eebcafc695"),
    "w1128191043": Review("海口市", "云洞图书馆", "云洞图书馆.jpg",
                          "M149639342", "c74c21e9363712957faa2e2df29091eb69481fba"),
    "w166164157": Review("泉州市", "西街", "福建泉州西街 Xi jie, Quanzhou ,Fujian - panoramio.jpg",
                         "M56268187", "29a4b7d4ca6f01845d1cfe2ecb88c884ba3afe86"),
    "w192654032": Review("三亚市", "鹿回头公园", "海南省三亚市鹿回头公园 - panoramio (1).jpg",
                         "M53637243", "5f383787b010a96c4a206930c8c0a1968a0578d6"),
    "w277984477": Review("福州市", "南后街", "2018国庆南后街 02.jpg",
                         "M73414119", "4cd14e67197a778c589f467d9e16cfc070adb7bf"),
    "w641097234": Review("厦门市", "日光岩", "日光岩顶峰和山下的鼓浪屿与思明区 2.jpg",
                         "M81666874", "e7116464d32573a0b4e0d1937b10fd3975e644d5"),
    "w844022320": Review("万宁市", "万宁日月湾", "海口-万宁市-日月湾 - panoramio.jpg",
                         "M54582699", "414ce358ca376f3993b00c161953c6229b549c4d"),
}


def binding(known: dict) -> Review | None:
    reviewed = PHOTOS.get(known.get("id", ""))
    # Two legacy package rows store the same OSM ID with a shorter city
    # suffix. This is not a general fuzzy-name or homonym fallback.
    if not reviewed or known.get("name") != reviewed.name:
        return None
    if known.get("city") == reviewed.city or (
            known["id"] in {"n4619876791", "w844022320"} and
            known.get("city") == reviewed.city.removesuffix("市")):
        return reviewed
    return None


def matches(reviewed: Review, item: dict) -> bool:
    return (item.get("title"), item.get("sourceId"), item.get("originalSha1")) in reviewed.views


def approved_aspect(width, height, title, source, sha):
    if .85 <= width/height <= 2.6:
        return True
    # This portrait's roof and plaque have been checked together in the
    # narrow, square and wide crops. Do not admit arbitrary tall frames.
    return ((width, height) == (960, 1280) and
            (title, source, sha) in PHOTOS["w1248796466"].views)

